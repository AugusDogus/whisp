require "minitest/autorun"
require_relative "../beta_gate"

class BetaGateTest < Minitest::Test
  def test_one_platform_or_both_for_shared_code
    assert_equal ["ios"], BetaGate.platforms(["apps/ios/Whisp/Camera/CameraScreen.swift"])
    assert_equal ["android"], BetaGate.platforms(["apps/android/app/src/main/res/values/strings.xml"])
    assert_equal %w[ios android], BetaGate.platforms(["packages/whisp-core/src/outbox.rs"])
    assert_equal %w[ios android], BetaGate.platforms(["packages/whisp-mls/Cargo.lock"])
    assert_equal ["ios"], BetaGate.platforms(["apps/ios/project.yml", "apps/android/app/src/test/CameraTest.kt", "packages/whisp-mls/README.md"])
    assert_empty BetaGate.platforms(["docs/native/release.md", "tooling/ci/release/fastlane/Fastfile"])
  end

  def test_shared_version_starts_a_release_and_checks_both_apps
    path = "apps/Version.xcconfig"
    assert_includes BetaGate.push_paths("release"), path
    assert_equal %w[ios android], BetaGate.platforms([path])
    assert_equal %w[ci native-ios native-android], BetaGate.checks([path])
  end

  def test_requires_every_applicable_push_check
    assert_equal %w[ci native-ios], BetaGate.checks(["apps/ios/project.yml"])
    assert_equal %w[ci native-android native-e2e], BetaGate.checks(["apps/android/gradle.properties", "packages/api/src/index.ts"])
    assert_equal %w[ci native-ios native-android native-core native-e2e], BetaGate.checks(["packages/whisp-core/src/send.rs"])
  end

  def test_missing_and_running_checks_wait_and_only_success_passes
    assert_equal ["ci"], BetaGate.pending(["ci"], [])
    run = { "path" => ".github/workflows/ci.yml", "status" => "in_progress" }
    assert_equal ["ci"], BetaGate.pending(["ci"], [run])
    run["status"] = "completed"
    %w[cancelled skipped failure].each do |result|
      assert_raises(RuntimeError) { BetaGate.pending(["ci"], [run.merge("conclusion" => result)]) }
    end
    assert_empty BetaGate.pending(["ci"], [run.merge("conclusion" => "success")])
  end
end
