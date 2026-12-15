# Development signing key

`dev-debug.jks` signs the test APKs that CI publishes, so that every new build installs over the
previous one on your phone (Android refuses an update signed with a different key).

**This key is public on purpose and is for development builds only.** Anyone can sign an APK
with it. Never use it for a store release or for anything users rely on; make a new, private key
for that and keep it in a GitHub secret.

- store password / key password: `yue2-dev-only`
- alias: `yue2dev`
