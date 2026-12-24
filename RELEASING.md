# Releasing

For maintainers. A version on Maven Central can never be changed or removed.

## Once

- **Token.** Generate one at [central.sonatype.com/usertoken](https://central.sonatype.com/usertoken), and put the Base64 text the portal shows for the `Authorization` header into the Keychain. The command asks for it, so it is in no file and no shell history:

  ```sh
  security add-generic-password -a "$USER" -s maven-central-token -T "" -w
  ```

  With `-T ""` macOS asks you each time something wants to read it.
- **Signing key.** A GPG key whose public part is on a key server: `gpg --keyserver keys.openpgp.org --send-keys <id>`.

## Each time

1. Set `atscriptJavaVersion` in `gradle.properties` to the version, without `-SNAPSHOT`, and the same version in `packages/java/package.json` and where `example/` and `docs/` name it.
2. `./gradlew build`, with `POSTGRES_URI`, `MYSQL_URI` and `MONGODB_URI` set, and `node scripts/try-example.mjs <empty directory>`.
3. Sign and collect the modules in `build/central`. The key and its passphrase are only in the environment of this one command:

   ```sh
   read -rs "SIGNING_PASSWORD?Passphrase: " && export SIGNING_PASSWORD
   SIGNING_KEY="$(gpg --armor --export-secret-keys <id>)" ./gradlew --no-daemon publish
   unset SIGNING_PASSWORD
   ```

4. Look at what would be uploaded. This checks files, signatures, checksums and POMs, makes the bundle, and sends nothing:

   ```sh
   node scripts/central.mjs 0.1.0
   ```

5. Upload it. The token is read from the Keychain now, and not shown:

   ```sh
   node scripts/central.mjs 0.1.0 --upload
   ```

   Central checks the bundle and keeps it. If the command stops after "Uploaded as", do not repeat it: look in the portal.
6. Press **Publish** at [central.sonatype.com/publishing/deployments](https://central.sonatype.com/publishing/deployments), or **Drop**.
7. When Central has the version: `pnpm --filter @atscript/java publish`, then the documentation, a tag, and the next `-SNAPSHOT`.

`pnpm test:release` tests the script; it asks neither the Keychain nor the network.
