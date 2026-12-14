require "minitest/autorun"
require_relative "../fastlane/testflight_beta"

class TestFlightBetaTest < Minitest::Test
  Detail = Struct.new(:external_build_state, :auto_notify_enabled)
  Group = Struct.new(:name, :is_internal_group, :fetch_builds)
  App = Struct.new(:id, :get_beta_groups)
  Build = Struct.new(:id, :app_id, :platform, :app_version, :version, :processing_state, :expired,
                     :uses_non_exempt_encryption, :build_beta_detail, :beta_app_review_submission) do
    def add_beta_groups(beta_groups:)
      beta_groups.fetch(0).fetch_builds << self
    end

    def post_beta_app_review_submission
      raise "duplicate submission" if beta_app_review_submission
      self.beta_app_review_submission = true
      build_beta_detail.external_build_state = "WAITING_FOR_BETA_REVIEW"
    end

    def get_beta_build_localizations
      []
    end
  end

  def setup
    @group = Group.new("Public Beta", false, [])
    @app = App.new("whisp", [@group])
    @build = Build.new("id", "whisp", "IOS", "0.4.3", "1007", "VALID", false, false, Detail.new("READY_FOR_BETA_SUBMISSION", true))
    @notes = []
  end

  def post_beta_build_localizations(build_id:, attributes:)
    @notes << [build_id, attributes.fetch(:locale)]
  end

  def distribute
    TestFlightBeta.distribute(app: @app, build: @build, version: "0.4.3", number: 1007, api: self) { @build }
  end

  def test_links_and_submits_only_once_even_after_a_retry
    2.times { assert_equal "WAITING_FOR_BETA_REVIEW", distribute }
    assert_equal [@build], @group.fetch_builds
    assert_equal [["id", "en-US"]], @notes
    assert @build.beta_app_review_submission
  end

  def test_resumes_after_linking_without_overwriting_existing_notes
    @group.fetch_builds << @build
    @build.define_singleton_method(:get_beta_build_localizations) do
      [Struct.new(:locale, :whats_new).new("en-US", "Try the new camera")]
    end
    assert_equal "WAITING_FOR_BETA_REVIEW", distribute
    assert_empty @notes
    assert_equal [@build], @group.fetch_builds
  end

  def test_group_assignment_can_start_review_without_an_explicit_submission
    @build.define_singleton_method(:add_beta_groups) do |beta_groups:|
      beta_groups.first.fetch_builds << self
      build_beta_detail.external_build_state = "IN_BETA_REVIEW"
    end
    assert_equal "IN_BETA_REVIEW", distribute
    refute @build.beta_app_review_submission
  end

  def test_ineligible_builds_do_not_reach_testers
    { version: "1006", app_version: "0.4.2", platform: "MAC_OS", app_id: "other",
      expired: true, processing_state: "INVALID", uses_non_exempt_encryption: nil }.each do |field, value|
      original = @build[field]
      @build[field] = value
      assert_raises(RuntimeError) { distribute }
      @build[field] = original
    end
    @build.build_beta_detail.external_build_state = "BETA_REJECTED"
    assert_raises(RuntimeError) { distribute }
    assert_empty @group.fetch_builds
    assert_empty @notes
  end

  def test_missing_or_ambiguous_external_group_stops_distribution
    @group.is_internal_group = true
    assert_raises(RuntimeError) { distribute }
    @group.is_internal_group = false
    @app.get_beta_groups << @group.dup
    assert_raises(RuntimeError) { distribute }
    assert_empty @notes
  end
end
