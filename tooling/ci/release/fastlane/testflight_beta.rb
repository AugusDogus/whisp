# Distribution runs after upload, including retries where Apple already has the binary.
module TestFlightBeta
  GROUP = "Public Beta"
  NOTES = "Please test capturing, saving, sending and opening photos and videos. Report problems through TestFlight with your phone model and the steps that led to the issue."
  SUBMITTED = %w[WAITING_FOR_BETA_REVIEW IN_BETA_REVIEW BETA_APPROVED READY_FOR_BETA_TESTING IN_BETA_TESTING].freeze

  module_function

  def distribute(app:, build:, version:, number:, api:)
    unless build.app_id == app.id && build.platform == "IOS" && build.app_version == version && build.version == number.to_s
      raise "TestFlight returned a different build than whisp #{version} (#{number}). No submission made."
    end
    unless build.processing_state == "VALID" && build.expired == false && build.uses_non_exempt_encryption == false
      raise "Check processing, expiration and export compliance for build #{number} in App Store Connect."
    end
    groups = app.get_beta_groups.select { |group| group.name == GROUP && group.is_internal_group == false }
    raise "Expected exactly one external #{GROUP} group for whisp." unless groups.size == 1

    group = groups.first
    detail = build.build_beta_detail
    state = detail.external_build_state
    unless state == "READY_FOR_BETA_SUBMISSION" || SUBMITTED.include?(state)
      raise "TestFlight build #{number} is #{state}. Check its review status in App Store Connect."
    end

    if state == "READY_FOR_BETA_SUBMISSION" && !build.beta_app_review_submission
      set_notes(api, build)
      unless detail.auto_notify_enabled
        api.patch_build_beta_details(build_beta_details_id: detail.id, attributes: { autoNotifyEnabled: true })
      end
    end
    linked = -> { group.fetch_builds.any? { |item| item.id == build.id } }
    build.add_beta_groups(beta_groups: groups) unless linked.call
    raise "Build #{number} is not linked to #{GROUP}. Retry distribution." unless linked.call

    # A group assignment can itself advance the review state.
    current = yield
    if current.build_beta_detail.external_build_state == "READY_FOR_BETA_SUBMISSION" && !current.beta_app_review_submission
      current.post_beta_app_review_submission
      current = yield
    end
    result = current.build_beta_detail.external_build_state
    raise "TestFlight has not confirmed submission of build #{number} (#{result}). Retry distribution." unless SUBMITTED.include?(result)

    result
  end

  def set_notes(api, build)
    locale = build.get_beta_build_localizations.find { |item| item.locale == "en-US" }
    if locale.nil?
      api.post_beta_build_localizations(build_id: build.id, attributes: { locale: "en-US", whatsNew: NOTES })
    elsif locale.whats_new.to_s.empty?
      api.patch_beta_build_localizations(localization_id: locale.id, attributes: { whatsNew: NOTES })
    end
  end
end
