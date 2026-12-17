# Run manually from store-titles.yml. Only patch names in existing localizations.
module StoreTitles
  APP = "whisp.chat"
  TITLE = "whisp"

  module_function

  def apple(app)
    raise "Expected the App Store Connect record for #{APP}" unless app&.bundle_id == APP

    info = app.fetch_edit_app_info || app.fetch_latest_app_info
    raise "No App Store information for #{APP}" unless info

    locales = info.get_app_info_localizations
    raise "No App Store localizations for #{APP}" if locales.empty?

    locales.each do |item|
      next if item.name == TITLE

      puts "Updating App Store name for #{item.locale} (#{info.state})"
      item.update(attributes: { name: TITLE })
    end
    verify("App Store", locales.map(&:locale), info.get_app_info_localizations.to_h { |item| [item.locale, item.name] })
  end

  def play(service)
    # Play exposes listing reads through edits. Discard any uncommitted edit,
    # including the fresh one used to verify the committed names.
    edit = service.insert_edit(APP).id
    listings = service.list_edit_listings(APP, edit).listings
    raise "No Play listings for #{APP}" if listings.nil? || listings.empty?

    changes = listings.reject { |item| item.title == TITLE }
    unless changes.empty?
      changes.each do |item|
        puts "Updating Google Play title for #{item.language}"
        title = Google::Apis::AndroidpublisherV3::Listing.new(title: TITLE)
        service.patch_edit_listing(APP, edit, item.language, title)
      end
      # The default commit behavior cancels any review already in progress.
      service.commit_edit(APP, edit, changes_in_review_behavior: "ERROR_IF_IN_REVIEW")
      edit = nil
      edit = service.insert_edit(APP).id
    end
    current = service.list_edit_listings(APP, edit).listings
    verify("Google Play", listings.map(&:language), current.to_h { |item| [item.language, item.title] })
  ensure
    service.delete_edit(APP, edit) if edit
  end

  def verify(store, locales, current)
    unless current == locales.to_h { |locale| [locale, TITLE] }
      raise "#{store} did not confirm the title for every locale. Check the store console."
    end
    puts "#{store} confirmed '#{TITLE}' for #{locales.join(', ')}."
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
    StoreTitles.play(service)
  else
    abort "Usage: ruby store_titles.rb apple|play"
  end
end
