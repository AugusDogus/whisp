-- The native install's encryption device, so new-whisp pushes can skip devices
-- that cannot open the whisp yet. Additive: rows from Expo and older clients stay null.
ALTER TABLE `push_token` ADD `deviceId` text;
