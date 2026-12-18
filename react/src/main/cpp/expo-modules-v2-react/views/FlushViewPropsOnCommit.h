#pragma once

#include <jsi/jsi.h>

namespace expo::modules::v2::react::views {
  /**
   * Makes the commits of the React Native instance that owns [rt] decode the committing thread's batch
   * of view props (`ViewPropsBatch`) before they mount: a commit hook on its `UIManager`, registered
   * once per runtime. Returns false when [rt] has no `UIManager` yet - stage at once then.
   *
   * Call it on the JS thread, where a commit stages its props, before staging in a batch.
   */
  bool ensureFlushOnCommit(facebook::jsi::Runtime& rt);
} // namespace expo::modules::v2::react::views
