# Only runs for pushes to main. No release credentials are available in this job.
require "json"
require "open3"
require "yaml"

module BetaGate
  WORKFLOWS = File.expand_path("../../../.github/workflows", __dir__)

  module_function

  def push_paths(name)
    workflow = YAML.safe_load(File.read(File.join(WORKFLOWS, "#{name}.yml")), aliases: true)
    triggers = workflow.fetch("on") { workflow.fetch(true) } # YAML 1.1 parses "on" as true.
    triggers.fetch("push")["paths"]
  end

  def platforms(paths)
    # A mixed commit can change iOS code and just Android tests, for example.
    exclusions = push_paths("release").grep(/^!/).map { |glob| glob.delete_prefix("!") }
    paths = paths.reject { |path| exclusions.any? { |glob| File.fnmatch?(glob, path, File::FNM_DOTMATCH) } }
    return %w[ios android] if paths.include?("apps/Version.xcconfig")
    return %w[ios android] if paths.any? { |path| path.start_with?("packages/whisp-core/", "packages/whisp-mls/") }

    %w[ios android].select { |platform| paths.any? { |path| path.start_with?("apps/#{platform}/") } }
  end

  def checks(paths)
    # Match the same literal paths and directory/** patterns as the push workflows.
    %w[ci native-ios native-android native-core native-e2e].select do |name|
      patterns = push_paths(name)
      patterns.nil? || paths.any? { |path| patterns.any? { |pattern| File.fnmatch?(pattern, path, File::FNM_DOTMATCH) } }
    end
  end

  def pending(required, runs)
    required.select do |name|
      run = runs.find { |r| r["path"] == ".github/workflows/#{name}.yml" }
      next true unless run && run["status"] == "completed"
      raise "#{name} ended with #{run['conclusion']}. Fix CI before releasing." unless run["conclusion"] == "success"

      false
    end
  end

  def read(*args)
    output, status = Open3.capture2(*args)
    raise "#{args.first} failed while checking the release commit" unless status.success?

    output
  end

  def wait_for_checks(paths, sha)
    required = checks(paths)
    root = "repos/#{ENV.fetch('GITHUB_REPOSITORY')}"
    loop do
      runs = JSON.parse(read("gh", "api", "#{root}/actions/runs?branch=main&event=push&head_sha=#{sha}&per_page=100"))
      waiting = pending(required, runs.fetch("workflow_runs"))
      if waiting.empty?
        # The API and database must reach production before a dependent client.
        status = JSON.parse(read("gh", "api", "#{root}/commits/#{sha}/status"))
        deployment = status.fetch("statuses").find { |s| s["context"] == "Vercel" }
        break if deployment && deployment["state"] == "success"
        raise "Production deployment failed for #{sha}" if deployment && %w[failure error].include?(deployment["state"])

        waiting << "Vercel"
      end
      puts "Waiting for #{waiting.join(', ')} on #{sha}"
      sleep 30
    end
  end
end

# Usage: beta_gate.rb platforms   selects the platforms to build
#        beta_gate.rb wait        returns once every check of this commit passed
if $PROGRAM_NAME == __FILE__
  $stdout.sync = true
  sha = ENV.fetch("GITHUB_SHA")
  paths = BetaGate.read("git", "diff", "--no-renames", "--name-only", "-z", ENV.fetch("BEFORE_SHA"), sha).split("\0")
  case ARGV
  when ["platforms"]
    targets = BetaGate.platforms(paths)
    abort "No native platform changed" if targets.empty?
    File.open(ENV.fetch("GITHUB_OUTPUT"), "a") { |f| f.puts "platforms=#{targets.size == 2 ? 'both' : targets.first}" }
  when ["wait"]
    BetaGate.wait_for_checks(paths, sha)
  else
    abort "Usage: beta_gate.rb platforms|wait"
  end
end
