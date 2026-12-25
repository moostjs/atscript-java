# Releasing

For maintainers. A version on Maven Central can never be changed or removed.

## Once

- **Token.** Generate one at [central.sonatype.com/usertoken](https://central.sonatype.com/usertoken), and put the Base64 text the portal shows for the `Authorization` header into the Keychain. The command asks for it, so it is in no file and no shell history:

  ```sh
  security add-generic-password -a "$USER" -s maven-central-token -T "" -w
  ```

  With `-T ""` macOS asks you each time something wants to read it.
- **Signing key.** A GPG key whose public part, with its name and address, is on a key server. `gpg --keyserver keys.openpgp.org --send-keys <id>` sends it, and [keys.openpgp.org/manage](https://keys.openpgp.org/manage) confirms the address.

## Each time

1. Set `atscriptJavaVersion` in `gradle.properties` to the version, without `-SNAPSHOT`, and the same version in `packages/java/package.json` and where `example/`, `docs/` and `skills/` name it.
2. `./gradlew build`, `pnpm test:generator` and `node scripts/try-example.mjs <empty directory>`. The build asks no database: also run `node conformance/live.ts <address>` for PostgreSQL, MySQL, MariaDB and MongoDB, and `node as-test/run.ts` for each database.
3. Unlock the key: gpg asks for the passphrase and remembers it for ten minutes. Then sign the modules and collect them in `build/central`:

   ```sh
   export GPG_TTY=$(tty)
   echo | gpg --local-user <id> --sign --output /dev/null --yes
   SIGNING_KEY_ID=<id> ./gradlew publish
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
