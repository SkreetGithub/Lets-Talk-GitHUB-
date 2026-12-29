# Signing the store file (owner steps)

Google needs the store file signed with an upload key. You make it, you keep it. Nobody else needs the password. Do this once.

**First, the server key.** In GitHub, open the Let Talk repo's **Settings > Secrets and variables > Actions > New repository secret**. Name:
`LETTALK_SUPABASE_ANON_KEY`. Value: the *anon* (public) key from Supabase, **Project Settings > API Keys**. Never the service_role key. Without it nobody can sign in,
so the build refuses to make a signed file.

1. On the Mac mini, open Android Studio, then **Build > Generate Signed App Bundle**. Choose **Create new** under the key store path.
2. Save it as `lettalk-upload.jks` somewhere private (not in the project folder). Alias: `upload`. Use one strong password for both boxes. Validity: 30 years.
3. Put the file and the password in your password manager. If they are lost, Google can reset an upload key, but it takes time.
4. In GitHub, open the Let Talk repo's **Settings > Secrets and variables > Actions** and add two secrets:
   - `LETTALK_UPLOAD_KEYSTORE_BASE64`: in Terminal run `base64 -i lettalk-upload.jks | pbcopy`, then paste.
   - `LETTALK_UPLOAD_STORE_PASSWORD`: the password.

Then **Actions > Android build**, open the newest green run of `android/play-ready`, **Re-run jobs > Re-run all jobs** (there is no "Run workflow" button, because this
file is not on the main branch; a run older than 30 days can't be repeated, then any new commit starts one). A repeated run tests on all three test phones, and only such a run
signs; an ordinary push tests on one phone and leaves the file unsigned. The build makes a signed store file and checks it. When **everything** in it is green, open it and
download `LetTalk-store-bundle` at the bottom: the `.aab` inside is the file for Play Console. **Download it within 3 days**, then GitHub deletes it (repeat the run to get a new one). Every upload needs a higher `versionCode` (`app/build.gradle.kts`, now 3). Without the upload key the build says `STORE BUNDLE: UNSIGNED`.

Use a different key from Unique Pickups. When the app is created in Play Console, accept **Play App Signing**. Google then keeps the final app key.
