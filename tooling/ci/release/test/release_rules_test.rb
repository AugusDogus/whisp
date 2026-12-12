# Run: ruby tooling/ci/release/test/release_rules_test.rb
require "minitest/autorun"
require_relative "../fastlane/release_rules"

class CheckTest < Minitest::Test
  def test_accepts_a_number_above_every_store_number
    assert_equal [:ok, 42], ReleaseRules.check(number: 1007, store_numbers: [3, 42, 17])
  end

  def test_accepts_any_number_for_an_empty_store
    assert_equal [:ok, nil], ReleaseRules.check(number: 1, store_numbers: [])
  end

  def test_rejects_a_number_equal_to_the_highest
    kind, message = ReleaseRules.check(number: 42, store_numbers: [42])
    assert_equal :error, kind
    assert_includes message, "not above 42"
    assert_includes message, "BUILD_NUMBER_OFFSET"
  end

  def test_rejects_a_number_below_the_highest
    assert_equal :error, ReleaseRules.check(number: 1001, store_numbers: [1500]).first
  end
end

class AppStoreUploadTest < Minitest::Test
  def decide(builds:, retry_attempt:, version: "0.4.0", number: 1007)
    ReleaseRules.app_store_upload(number: number, version: version, retry_attempt: retry_attempt, builds: builds)
  end

  def test_uploads_a_new_build
    assert_equal [:upload], decide(builds: [ReleaseRules::Build.new(1006, "0.4.0", "VALID")], retry_attempt: false)
  end

  def test_skips_on_a_retry_when_an_earlier_attempt_got_the_build_there
    %w[PROCESSING VALID].each do |state|
      kind, message = decide(builds: [ReleaseRules::Build.new(1007, "0.4.0", state)], retry_attempt: true)
      assert_equal :skip, kind
      assert_includes message, "already has whisp 0.4.0 (1007)"
    end
  end

  def test_fails_on_a_first_attempt_when_the_build_number_is_taken
    kind, message = decide(builds: [ReleaseRules::Build.new(1007, "0.4.0", "VALID")], retry_attempt: false)
    assert_equal :error, kind
    assert_includes message, "Nothing was uploaded"
  end

  def test_fails_on_a_retry_when_the_build_is_another_version
    assert_equal :error, decide(builds: [ReleaseRules::Build.new(1007, "0.3.0", "VALID")], retry_attempt: true).first
  end

  def test_fails_on_a_retry_when_the_earlier_upload_was_rejected
    %w[FAILED INVALID].each do |state|
      assert_equal :error, decide(builds: [ReleaseRules::Build.new(1007, "0.4.0", state)], retry_attempt: true).first
    end
  end

  def test_fails_when_a_higher_build_number_exists
    kind, message = decide(builds: [ReleaseRules::Build.new(1010, "0.4.0", "VALID")], retry_attempt: true)
    assert_equal :error, kind
    assert_includes message, "1010"
  end
end

class PlayUploadTest < Minitest::Test
  def codes(beta: [], internal: [], alpha: [], production: [])
    { "internal" => internal, "alpha" => alpha, "beta" => beta, "production" => production }
  end

  def decide(track_codes:, retry_attempt:, number: 1007)
    ReleaseRules.play_upload(number: number, version: "0.4.0", retry_attempt: retry_attempt, track_codes: track_codes, track: "beta")
  end

  def test_uploads_a_new_version_code
    assert_equal [:upload], decide(track_codes: codes(production: [41], beta: [1006]), retry_attempt: false)
  end

  def test_skips_on_a_retry_when_the_code_is_already_on_the_track
    kind, message = decide(track_codes: codes(beta: [1007]), retry_attempt: true)
    assert_equal :skip, kind
    assert_includes message, "already on the Play beta track"
  end

  def test_fails_on_a_first_attempt_when_the_code_is_already_on_the_track
    assert_equal :error, decide(track_codes: codes(beta: [1007]), retry_attempt: false).first
  end

  def test_fails_when_the_code_is_on_another_track
    kind, message = decide(track_codes: codes(internal: [1007]), retry_attempt: true)
    assert_equal :error, kind
    assert_includes message, "internal"
  end

  def test_fails_when_a_higher_code_shadows_this_one
    kind, message = decide(track_codes: codes(production: [1010]), retry_attempt: true)
    assert_equal :error, kind
    assert_includes message, "1010"
  end
end
