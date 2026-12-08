import SwiftUI
import WhispCore

/// The top of a profile: a banner that stretches when pulled, the face over
/// its lower edge, the name, and whatever Discord adds (nameplate, server
/// tag, badges). With no Discord banner, the banner is the person's own
/// colors: their photo blurred, or their avatar's lit mesh.
struct ProfileHero<Below: View>: View {
  let person: Person
  let model: DiscordProfileModel?
  var ring: RingState = .none
  /// The screen draws the banner itself, full bleed behind the bar
  /// (`ProfileBanner`); the hero leaves `behindHeight` of room for its lower
  /// edge.
  var bannerBehind = false
  @ViewBuilder var below: Below
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @ScaledMetric(relativeTo: .largeTitle) private var scaledAvatar: CGFloat = 96

  static var bannerHeight: CGFloat { 136 }
  /// How far a banner drawn behind reaches below the top of the list.
  static var behindHeight: CGFloat { 84 }

  private var profile: DiscordProfile? { model?.profile.value }
  private var cosmetics: DiscordCosmetics? { profile?.cosmetics }
  private var name: String { profile?.name ?? person.name }
  private var face: Person {
    Person(
      id: person.id, name: name, imageURL: profile?.avatarUrl.flatMap(URL.init(string:)) ?? person.imageURL,
      isUnknown: person.isUnknown)
  }
  private var avatar: CGFloat { min(scaledAvatar, 128) }

  var body: some View {
    VStack(spacing: 0) {
      if bannerBehind {
        Color.clear.frame(height: Self.behindHeight)
      } else {
        ProfileBanner(person: face, cosmetics: cosmetics)
          .frame(height: Self.bannerHeight)
          .clipShape(.rect(cornerRadius: 28, style: .continuous))
          // Pulled down, the banner grows upward instead of leaving a gap.
          .visualEffect { content, proxy in
            let pull = max(0, proxy.frame(in: .scrollView).minY)
            return content.scaleEffect(1 + pull / Self.bannerHeight, anchor: .bottom)
          }
      }
      VStack(spacing: 10) {
        EmberRing(face, diameter: avatar, state: ring, surface: Color(.systemGroupedBackground))
          .overlay {
            if let url = cosmetics?.avatarDecorationUrl.flatMap(URL.init(string:)) {
              CachedImage(url: url) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }
                .frame(width: avatar * 1.27, height: avatar * 1.27)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            }
          }
          .padding(5)
          .background(Color(.systemGroupedBackground), in: .circle)
          .padding(.top, -avatar * 0.6)
        VStack(spacing: 2) {
          Text(name)
            .font(.system(.title, design: .rounded, weight: .bold))
            .multilineTextAlignment(.center)
            .accessibilityAddTraits(.isHeader)
          if let username = profile?.username {
            Text("@\(username)").font(.subheadline).foregroundStyle(.secondary)
          }
        }
        if cosmetics?.guildTag != nil || !(cosmetics?.badges ?? []).isEmpty || cosmetics?.nameplateUrl != nil {
          flair
        }
      }
      .padding(.horizontal, 16)
      below
    }
    .frame(maxWidth: .infinity)
    .redacted(reason: model?.profile == .loading && profile == nil ? .placeholder : [])
    .accessibilityElement(children: .contain)
  }

  private var flair: some View {
    HStack(spacing: 8) {
      if let url = cosmetics?.nameplateUrl.flatMap(URL.init(string:)) {
        CachedImage(url: url) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }
          .frame(maxWidth: 120, maxHeight: 24)
          .accessibilityLabel("Discord nameplate")
      }
      if let tag = cosmetics?.guildTag {
        HStack(spacing: 5) {
          if let url = tag.badgeUrl.flatMap(URL.init(string:)) {
            CachedImage(url: url) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }
              .frame(width: 16, height: 16)
          }
          Text(tag.tag).font(.caption.weight(.semibold))
        }
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(.fill.tertiary, in: .capsule)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Discord server tag: \(tag.tag)")
      }
      ForEach(cosmetics?.badges ?? [], id: \.self) { badge in
        if let asset = DiscordBadge.asset(for: badge) {
          Image(asset).resizable().scaledToFit().frame(width: 22, height: 22).accessibilityLabel(badge)
        }
      }
    }
  }
}

/// A profile's banner: the Discord banner or accent color, else the person's
/// own colors (their photo blurred, or their avatar's lit mesh).
struct ProfileBanner: View {
  let person: Person
  let cosmetics: DiscordCosmetics?
  /// Your own profile: without a Discord banner or accent, your signal color
  /// (`0xRRGGBB`), as Discord derives a banner color from the avatar. Nil
  /// keeps the photo or mesh.
  var ownColor: UInt32? = nil

  var body: some View {
    if let url = cosmetics?.bannerUrl.flatMap(URL.init(string:)) {
      Color.clear
        .overlay {
          CachedImage(url: url) { image in image.resizable().scaledToFill() } placeholder: { fallback }
        }
        .clipped()
        .accessibilityLabel("\(person.name)'s Discord banner")
    } else if let color = cosmetics?.accentColor ?? ownColor {
      LinearGradient(
        colors: [Color(rgb: color).mix(with: .white, by: 0.15), Color(rgb: color).mix(with: .black, by: 0.2)],
        startPoint: .topLeading, endPoint: .bottomTrailing
      )
      .accessibilityHidden(true)
    } else {
      fallback.accessibilityHidden(true)
    }
  }

  @ViewBuilder
  private var fallback: some View {
    if let url = person.imageURL {
      Color.clear
        .overlay {
          CachedImage(url: url) { image in
            image.resizable().scaledToFill().blur(radius: 30).saturation(1.2)
          } placeholder: {
            mesh
          }
        }
        .clipped()
    } else {
      mesh
    }
  }

  private var mesh: some View {
    Avatar.mesh(Avatar.palettes[Avatar.stableIndex(person.name, count: Avatar.palettes.count)])
      .overlay(LinearGradient(colors: [.clear, .black.opacity(0.18)], startPoint: .top, endPoint: .bottom))
      .overlay { Grain(opacity: 0.05) }
  }
}

extension ProfileHero where Below == EmptyView {
  init(person: Person, model: DiscordProfileModel?, ring: RingState = .none) {
    self.init(person: person, model: model, ring: ring) { EmptyView() }
  }
}

/// A number worth a glance on a profile: friends, groups, the top streak.
struct StatTile: View {
  let value: String
  let label: String
  let systemImage: String
  var tint: Color = .secondary

  var body: some View {
    VStack(alignment: .leading, spacing: 6) {
      // A fixed symbol box, so every tile's number and label line up.
      Image(systemName: systemImage)
        .font(.subheadline.weight(.semibold))
        .symbolRenderingMode(.hierarchical)
        .foregroundStyle(tint)
        .frame(height: 22, alignment: .leading)
      Text(value)
        .font(.number(.title2))
        .contentTransition(.numericText())
      Text(label)
        .font(.caption.weight(.medium))
        .foregroundStyle(.secondary)
        .lineLimit(2)
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    .padding(14)
    .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 22, style: .continuous))
    .accessibilityElement(children: .ignore)
    .accessibilityLabel("\(value) \(label)")
  }
}
