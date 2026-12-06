# Decisions behind the release lanes in Fastfile, kept free of store calls so
# tooling/ci/release/test/release_rules_test.rb can cover them. Each returns
# [:ok | :upload] to go on, [:skip, message] when an earlier attempt of the same
# run already delivered this build, or [:error, message] to stop.
module ReleaseRules
  # One App Store Connect build: its build number, version and processing state.
  Build = Struct.new(:number, :version, :state)

  # App Store Connect states of a build it accepted.
  ACCEPTED_STATES = %w[PROCESSING VALID].freeze

  module_function

  # Before building: the new number must be above every number the store has,
  # including the Expo app's EAS builds. Returns [:ok, highest] or [:error, message].
  def check(number:, store_numbers:)
    highest = store_numbers.max
    return [:ok, highest] if highest.nil? || highest < number

    [:error, "Build number #{number} is not above #{highest}, the highest build number the store already has. " \
             "Nothing was built. Raise BUILD_NUMBER_OFFSET in .github/workflows/release.yml so the next run's " \
             "number is above #{highest}, commit, and run the release again."]
  end

  # retry_attempt: true when this is not the run's first attempt. On a first
  # attempt the build number cannot be in the store yet (the check ran before
  # building), so finding it there means something else used it.
  def app_store_upload(number:, version:, retry_attempt:, builds:)
    same = builds.find { |build| build.number == number }
    if same
      if retry_attempt && same.version == version && ACCEPTED_STATES.include?(same.state)
        return [:skip, "App Store Connect already has whisp #{version} (#{number}), state #{same.state}. An earlier " \
                       "attempt of this run uploaded it, so nothing was uploaded now. It appears in TestFlight once " \
                       "processing ends."]
      end

      return [:error, "App Store Connect already has build #{number} (version #{same.version}, state #{same.state}), " \
                      "and it is not this run's earlier upload of #{version}. Nothing was uploaded. Start a new " \
                      "release run, which gets a new build number."]
    end

    higher = builds.map(&:number).select { |other| other > number }.max
    if higher
      return [:error, "App Store Connect already has build #{higher}, above this artifact's #{number}, so it would " \
                      "reject this upload. Nothing was uploaded. Start a new release run."]
    end

    [:upload]
  end

  # track_codes: { track name => version codes on it }, for every Play track.
  def play_upload(number:, version:, retry_attempt:, track_codes:, track:)
    if retry_attempt && track_codes.fetch(track).include?(number)
      return [:skip, "whisp #{version} (#{number}) is already on the Play #{track} track. An earlier attempt of " \
                     "this run released it, so nothing was uploaded now."]
    end

    holder = track_codes.find { |_, codes| codes.include?(number) }
    if holder
      return [:error, "Version code #{number} is already on the Play #{holder.first} track, and it is not this " \
                      "run's earlier release on #{track}. Nothing was uploaded. Start a new release run for a new " \
                      "version code."]
    end

    higher = track_codes.values.flatten.select { |other| other > number }.max
    if higher
      return [:error, "Play already has version code #{higher}, above this artifact's #{number}, so devices would " \
                      "never install it. Nothing was uploaded. Start a new release run."]
    end

    [:upload]
  end
end
