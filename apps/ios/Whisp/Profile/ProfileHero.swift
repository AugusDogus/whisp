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
  @ViewBuilder var below: Below
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @ScaledMetric(relativeTo: .largeTitle) private var scaledAvatar: CGFloat = 96

  static var bannerHeight: CGFloat { 136 }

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
      banner
        .frame(height: Self.bannerHeight)
        .clipShape(.rect(cornerRadius: 28, style: .continuous))
        // Pulled down, the banner grows upward instead of leaving a gap.
        .visualEffect { content, proxy in
          let pull = max(0, proxy.frame(in: .scrollView).minY)
          return content.scaleEffect(1 + pull / Self.bannerHeight, anchor: .bottom)
        }
      VStack(spacing: 10) {
        EmberRing(face, diameter: avatar, state: ring, surface: Color(.systemGroupedBackground))
          .overlay {
            if let url = cosmetics?.avatarDecorationUrl.flatMap(URL.init(string:)) {
              AsyncImage(url: url) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }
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

  @ViewBuilder
  private var banner: some View {
    if let url = cosmetics?.bannerUrl.flatMap(URL.init(string:)) {
      Color.clear
        .overlay {
          AsyncImage(url: url) { image in image.resizable().scaledToFill() } placeholder: { fallbackBanner }
        }
        .accessibilityLabel("\(name)'s Discord banner")
    } else if let accent = cosmetics?.accentColor {
      LinearGradient(
        colors: [Color(rgb: accent).mix(with: .white, by: 0.15), Color(rgb: accent).mix(with: .black, by: 0.2)],
        startPoint: .topLeading, endPoint: .bottomTrailing
      )
      .accessibilityHidden(true)
    } else {
      fallbackBanner.accessibilityHidden(true)
    }
  }

  /// Their own colors: a blurred photo, or the avatar's mesh with a soft vignette.
  @ViewBuilder
  private var fallbackBanner: some View {
    if let url = face.imageURL {
      Color.clear
        .overlay {
          AsyncImage(url: url) { image in
            image.resizable().scaledToFill().blur(radius: 30).saturation(1.2)
          } placeholder: {
            meshBanner
          }
        }
        .clipped()
    } else {
      meshBanner
    }
  }

  private var meshBanner: some View {
    Avatar.mesh(Avatar.palettes[Avatar.stableIndex(name, count: Avatar.palettes.count)])
      .overlay(LinearGradient(colors: [.clear, .black.opacity(0.18)], startPoint: .top, endPoint: .bottom))
      .overlay { Grain(opacity: 0.05) }
  }

  private var flair: some View {
    HStack(spacing: 8) {
      if let url = cosmetics?.nameplateUrl.flatMap(URL.init(string:)) {
        AsyncImage(url: url) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }
          .frame(maxWidth: 120, maxHeight: 24)
          .accessibilityLabel("Discord nameplate")
      }
      if let tag = cosmetics?.guildTag {
        HStack(spacing: 5) {
          if let url = tag.badgeUrl.flatMap(URL.init(string:)) {
            AsyncImage(url: url) { image in image.resizable().scaledToFit() } placeholder: { Color.clear }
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
      Image(systemName: systemImage)
        .font(.subheadline.weight(.semibold))
        .symbolRenderingMode(.hierarchical)
        .foregroundStyle(tint)
      Text(value)
        .font(.number(.title2))
        .contentTransition(.numericText())
      Text(label)
        .font(.caption.weight(.medium))
        .foregroundStyle(.secondary)
        .lineLimit(2)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .padding(14)
    .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 22, style: .continuous))
    .accessibilityElement(children: .ignore)
    .accessibilityLabel("\(value) \(label)")
  }
}
