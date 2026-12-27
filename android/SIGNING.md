# Signing the store file (owner steps)

Google needs the store file signed with an upload key. You make it, you keep it. Nobody else needs the password. Do this once.

1. On the Mac mini, open Android Studio, then **Build > Generate Signed App Bundle**. Choose **Create new** under the key store path.
2. Save it as `lettalk-upload.jks` somewhere private (not in the project folder). Alias: `upload`. Use one strong password for both boxes. Validity: 30 years.
3. Put the file and the password in your password manager. If they are lost, Google can reset an upload key, but it takes time.
4. In GitHub, open the Let Talk repo's **Settings > Secrets and variables > Actions** and add two secrets:
   - `LETTALK_UPLOAD_KEYSTORE_BASE64`: in Terminal run `base64 -i lettalk-upload.jks | pbcopy`, then paste.
   - `LETTALK_UPLOAD_STORE_PASSWORD`: the password.

The next build makes a signed store file by itself and checks it. Until then the build says `STORE BUNDLE: UNSIGNED`.

Use a different key from Unique Pickups. When the app is created in Play Console, accept **Play App Signing**. Google then keeps the final app key.
