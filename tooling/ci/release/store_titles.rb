# Run manually from store-titles.yml. Only patch names in existing localizations.
require "json"

module StoreTitles
  APP = "whisp.chat"
  APPLE_TITLE = "whisp: ephemeral messaging"
  PLAY_TITLE = "whisp"

  module_function

  def apple(app)
    raise "Expected the App Store Connect record for #{APP}" unless app&.bundle_id == APP

    info = app.fetch_edit_app_info || app.fetch_latest_app_info
    raise "No App Store information for #{APP}" unless info

    locales = info.get_app_info_localizations
    raise "No App Store localizations for #{APP}" if locales.empty?

    locales.each do |item|
      next if item.name == APPLE_TITLE

      puts "Updating App Store name for #{item.locale} (#{info.state})"
      item.update(attributes: { name: APPLE_TITLE })
    end
    current = info.get_app_info_localizations.to_h { |item| [item.locale, item.name] }
    verify("App Store", APPLE_TITLE, locales.map(&:locale), current)
  end

  def play(service)
    # Play exposes listing reads through edits. Discard any uncommitted edit,
    # including the fresh one used to verify the committed names.
    edit = service.insert_edit(APP).id
    listings = service.list_edit_listings(APP, edit).listings
    raise "No Play listings for #{APP}" if listings.nil? || listings.empty?

    changes = listings.reject { |item| item.title == PLAY_TITLE }
    unless changes.empty?
      changes.each do |item|
        puts "Updating Google Play title for #{item.language}"
        title = Google::Apis::AndroidpublisherV3::Listing.new(title: PLAY_TITLE)
        service.patch_edit_listing(APP, edit, item.language, title)
      end
      commit_play(service, edit)
      edit = nil
      edit = service.insert_edit(APP).id
    end
    current = service.list_edit_listings(APP, edit).listings
    verify("Google Play", PLAY_TITLE, listings.map(&:language), current.to_h { |item| [item.language, item.title] })
  ensure
    service.delete_edit(APP, edit) if edit
  end

  def commit_play(service, edit)
    # Keep any active review intact, including when Play requires a draft.
    options = { changes_in_review_behavior: "ERROR_IF_IN_REVIEW" }
    service.commit_edit(APP, edit, **options)
  rescue Google::Apis::ClientError => error
    raise unless play_message(error).include?("Please set the query parameter changesNotSentForReview to true")

    service.commit_edit(APP, edit, **options, changes_not_sent_for_review: true)
    puts "Google Play saved the title but requires manual review submission in Play Console."
  end

  # The client can report only "Invalid request" for a response without details.
  def play_message(error)
    body = JSON.parse(error.body.to_s)
    message = body["error"]["message"] if body.is_a?(Hash) && body["error"].is_a?(Hash)
    message.is_a?(String) ? message : error.message
  rescue JSON::ParserError
    error.message
  end

  def verify(store, title, locales, current)
    unless current == locales.to_h { |locale| [locale, title] }
      raise "#{store} did not confirm the title for every locale. Check the store console."
    end
    puts "#{store} confirmed '#{title}' for #{locales.join(', ')}."
  end
end

if $PROGRAM_NAME == __FILE__
  case ARGV.fetch(0)
  when "apple"
    require "spaceship"
    Spaceship::ConnectAPI.token = Spaceship::ConnectAPI::Token.create(
      key_id: ENV.fetch("APP_STORE_CONNECT_API_KEY_ID").strip,
      issuer_id: ENV.fetch("APP_STORE_CONNECT_API_ISSUER_ID").strip,
      key: ENV.fetch("APP_STORE_CONNECT_API_KEY_P8").strip
    )
    StoreTitles.apple(Spaceship::ConnectAPI::App.find(StoreTitles::APP))
  when "play"
    require "google/apis/androidpublisher_v3"
    require "googleauth"
    service = Google::Apis::AndroidpublisherV3::AndroidPublisherService.new
    service.authorization = Google::Auth::ServiceAccountCredentials.make_creds(
      json_key_io: StringIO.new(ENV.fetch("PLAY_SERVICE_ACCOUNT_JSON")),
      scope: Google::Apis::AndroidpublisherV3::AUTH_ANDROIDPUBLISHER
    )
    begin
      StoreTitles.play(service)
    rescue Google::Apis::ClientError => error
      abort "Google Play (HTTP #{error.status_code}): #{StoreTitles.play_message(error)}"
    end
  else
    abort "Usage: ruby store_titles.rb apple|play"
  end
end
