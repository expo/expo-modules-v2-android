#include <expo-modules-v2/views/EncodedViewProps.h>

#include <array>
#include <atomic>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <new>
#include <unordered_map>
#include <utility>
#include <vector>

namespace expo::modules::v2::views {
  namespace {
    /**
     * Handle -> instance. It doesn't own the instances: an instance removes itself in its destructor,
     * under the same lock. Leaked on purpose: instances can be released by threads that outlive static
     * destruction at process exit.
     */
    struct Registry {
      std::mutex mutex;
      std::unordered_map<int64_t, const EncodedViewProps*> entries;
      /**
       * Memory of the instances made since the UI thread last read one: each block and its table
       * entry, which the JS thread just wrote, so they are cold on the UI thread. The first read of a
       * mount prefetches them all at once, so the misses overlap where one read at a time takes them
       * one after another. Prefetching memory that was freed in the meantime does no harm.
       */
      std::vector<std::pair<const void*, size_t>> recent;
    };

    /** How many recent instances the registry keeps for a prefetch, and how much of each it touches. */
    constexpr size_t kMaxRecent = 1024;
    constexpr size_t kPrefetchBytes = 512;
    constexpr size_t kCacheLine = 64;

    Registry& registry() {
      static auto* instance = new Registry();
      return *instance;
    }

    std::atomic<int64_t> nextHandle{1};
    std::atomic<int64_t> revisionCounter{0};

    /** A view has at most 64 props: `ViewPropsDecoder.MAX_PROPS`. */
    constexpr size_t kMaxProps = 64;

    template<typename T>
    T readAt(const uint8_t* at) {
      T value;
      std::memcpy(&value, at, sizeof(T));
      return value;
    }

    template<typename T>
    void writeAt(uint8_t* at, const T value) {
      std::memcpy(at, &value, sizeof(T));
    }
  } // namespace

  EncodedViewProps::~EncodedViewProps() {
    // A lookup that holds the lock reads this instance before the lock is ours, while its memory is
    // still allocated. Erasing under the lock keeps any later lookup from finding it.
    Registry& table = registry();
    std::lock_guard lock(table.mutex);
    table.entries.erase(handle_);
  }

  int64_t EncodedViewProps::revisionAt(const size_t index) const {
    return readAt<int64_t>(block() + index * sizeof(int64_t));
  }

  const EncodedViewProps::SharedBytes& EncodedViewProps::sharedAt(const size_t index) const {
    for (const auto& [propIndex, bytes] : shared_) {
      if (propIndex == index) {
        return bytes;
      }
    }
    std::abort();
  }

  uint32_t EncodedViewProps::offsetAt(const size_t index) const {
    return readAt<uint32_t>(block() + offsetsAt(propCount_) + index * sizeof(uint32_t));
  }

  EncodedViewProps::Shared EncodedViewProps::create(
    const EncodedViewProps* previous,
    const size_t propCount,
    const int64_t revision,
    const Change* changes,
    const size_t changeCount
  ) {
    std::array<int, kMaxProps> changeOf{};
    changeOf.fill(-1);
    for (size_t i = 0; i < changeCount; i++) {
      changeOf[changes[i].index] = static_cast<int>(i);
    }
    const auto previousHas = [&](const size_t index) {
      return previous != nullptr && index < previous->propCount_;
    };

    // Only bytes that stay inline count: a large prop gets a buffer of its own.
    size_t byteCount = 0;
    for (size_t index = 0; index < propCount; index++) {
      if (const int change = changeOf[index]; change >= 0) {
        const size_t size = changes[change].reset ? 0 : changes[change].size;
        byteCount += size > kSharedThreshold ? 0 : size;
      } else if (previousHas(index)) {
        byteCount += previous->offsetAt(index + 1) - previous->offsetAt(index);
      }
    }

    const size_t blockSize = bytesAt(propCount) + byteCount;
    void* memory = ::operator new(sizeof(EncodedViewProps) + blockSize);
    const int64_t handle = nextHandle.fetch_add(1, std::memory_order_relaxed);
    auto* instance = new (memory) EncodedViewProps(handle, propCount);
    // Owned from here on, so nothing below leaks it if it throws. The destructor erases a handle that
    // isn't registered yet without harm.
    Shared shared(instance, [](const EncodedViewProps* props) {
      props->~EncodedViewProps();
      ::operator delete(const_cast<EncodedViewProps*>(props));
    });

    uint8_t* block = instance->block();
    uint8_t* const bytes = block + bytesAt(propCount);
    uint32_t offset = 0;
    for (size_t index = 0; index < propCount; index++) {
      int64_t propRevision = 0;
      State state = kUnset;
      const uint8_t* source = nullptr;
      size_t size = 0;
      if (const int change = changeOf[index]; change >= 0) {
        propRevision = revision;
        state = changes[change].reset ? kReset : kValue;
        source = changes[change].bytes;
        size = changes[change].reset ? 0 : changes[change].size;
        if (size > kSharedThreshold) {
          instance->shared_.emplace_back(index, std::make_shared<const std::vector<uint8_t>>(source, source + size));
          state = kSharedValue;
          size = 0;
        }
      } else if (previousHas(index)) {
        propRevision = previous->revisionAt(index);
        state = previous->stateAt(index);
        if (state == kSharedValue) {
          // Shared, not copied: the reason a large prop has a buffer of its own.
          instance->shared_.emplace_back(index, previous->sharedAt(index));
        } else {
          source = previous->bytes() + previous->offsetAt(index);
          size = previous->offsetAt(index + 1) - previous->offsetAt(index);
        }
      }
      writeAt<int64_t>(block + index * sizeof(int64_t), propRevision);
      writeAt<uint32_t>(block + offsetsAt(propCount) + index * sizeof(uint32_t), offset);
      block[statesAt(propCount) + index] = state;
      if (size > 0) {
        std::memcpy(bytes + offset, source, size);
        offset += static_cast<uint32_t>(size);
      }
    }
    writeAt<uint32_t>(block + offsetsAt(propCount) + propCount * sizeof(uint32_t), offset);

    Registry& table = registry();
    std::lock_guard lock(table.mutex);
    const auto [entry, inserted] = table.entries.emplace(handle, instance);
    if (table.recent.size() + 2 <= kMaxRecent) {
      table.recent.emplace_back(instance, sizeof(EncodedViewProps) + blockSize);
      table.recent.emplace_back(&*entry, sizeof(*entry));
    }
    return shared;
  }

  int64_t EncodedViewProps::writeChangesOf(
    const int64_t handle,
    kolibri::binary::BinaryBuffer& out,
    const int64_t* mounted,
    const size_t mountedCount
  ) {
    Registry& table = registry();
    std::lock_guard lock(table.mutex);
    if (!table.recent.empty()) {
      for (const auto& [address, size] : table.recent) {
        const auto* bytes = static_cast<const uint8_t*>(address);
        for (size_t offset = 0; offset < size && offset < kPrefetchBytes; offset += kCacheLine) {
          __builtin_prefetch(bytes + offset, 0, 3);
        }
      }
      table.recent.clear();
    }
    const auto entry = table.entries.find(handle);
    if (entry == table.entries.end()) {
      return -1;
    }
    return static_cast<int64_t>(entry->second->writeChanges(out, mounted, mountedCount));
  }

  int64_t EncodedViewProps::nextRevision() {
    return revisionCounter.fetch_add(1, std::memory_order_relaxed) + 1;
  }

  size_t EncodedViewProps::writeChanges(
    kolibri::binary::BinaryBuffer& out,
    const int64_t* mounted,
    const size_t mountedCount
  ) const {
    const size_t countOffset = out.size();
    out.write<int32_t>(0);

    size_t count = 0;
    for (size_t index = 0; index < propCount_; index++) {
      const int64_t mountedRevision = mounted != nullptr && index < mountedCount ? mounted[index] : 0;
      const int64_t revision = revisionAt(index);
      if (revision == mountedRevision) {
        continue;
      }
      out.write<int32_t>(static_cast<int32_t>(index));
      out.write<int64_t>(revision);
      const State state = stateAt(index);
      if (state == kReset) {
        out.write<uint8_t>(kEntryReset);
      } else if (state == kSharedValue) {
        out.write<uint8_t>(kEntryValue);
        const SharedBytes& shared = sharedAt(index);
        out.writeBytes(shared->data(), shared->size());
      } else {
        out.write<uint8_t>(kEntryValue);
        const uint32_t start = offsetAt(index);
        out.writeBytes(bytes() + start, offsetAt(index + 1) - start);
      }
      count++;
    }
    out.writeAt<int32_t>(countOffset, static_cast<int32_t>(count));
    return count;
  }
} // namespace expo::modules::v2::views
