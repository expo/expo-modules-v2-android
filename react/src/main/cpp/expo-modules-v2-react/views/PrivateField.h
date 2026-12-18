#pragma once

namespace expo::modules::v2::react::views::detail {
  /**
   * Names one private field: [Tag] is the field's own tag type and [Member] the type of its member
   * pointer. Declares the accessor that [PrivateField] defines; the tag is its argument, so
   * argument-dependent lookup finds it. Each field has its own tag, so two fields of the same type
   * get two accessors.
   */
  template<typename Tag, typename Member>
  struct FieldTag {
    using MemberPointer = Member;
    friend Member memberPointer(Tag);
  };

  /**
   * Defines the accessor of [Tag] to return [member]. An explicit instantiation may name a private
   * member: `template struct PrivateField<Tag, &Owner::field_>;`.
   */
  template<typename Tag, typename Tag::MemberPointer member>
  struct PrivateField {
    friend typename Tag::MemberPointer memberPointer(Tag) { return member; }
  };

  /** The private field named by [Tag] of [object]. */
  template<typename Tag, typename Owner>
  const auto& field(const Owner& object) {
    return object.*memberPointer(Tag{});
  }
} // namespace expo::modules::v2::react::views::detail
