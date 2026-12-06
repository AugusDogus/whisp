-- The debug-only background upload test screen of the Expo app, its router
-- and its upload route are gone; nothing reads or writes this table any more.
-- Account deletion no longer queues its files, so delete any remaining rows'
-- UploadThing files (fileKey) before applying this if they matter.
DROP TABLE `background_upload_test_file`;
