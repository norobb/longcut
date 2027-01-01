# Building and publishing

The first build is in the [README](../README.md#build).

## Signing and CI

A release build is signed only if `~/.config/longcut/signing.properties` exists. `-Pplay` builds the variant for Google Play, without the self-updater.

[CI](../.github/workflows/ci.yml) tests what a push touched and publishes signed APKs: every push to `main` replaces the `ci` prerelease, a tag `v1.2.3` creates the release. It needs the signing key once, see [`tools/ci-secrets.sh`](../tools/ci-secrets.sh).

## Website, regions, README art

```sh
npx http-server web                              # needs range requests, python -m http.server has none
node --test tools/*-test.mjs                     # website, navigator and trip link tests
PMTILES=pmtiles tools/web-regions.sh denia       # region data for web/go/, from the release
tools/site-data.sh                               # rebuild website data and Wasm, needs the raw data
uv run --with fonttools python docs/readme/make.py   # hero, buttons and diagram
tools/readme-shots.sh                            # phone screenshots into the README
```

Region packages are built by [`packer/`](../packer/), see [CATALOG.md](CATALOG.md). The website is published from `web/` by [GitHub Actions](../.github/workflows/pages.yml).

## Google sign-in setup

Google only answers builds it knows. Without these steps everything else works; signing in fails with a message on Android and is not offered on the iPhone. There is no client secret, and nothing from the console goes into the Android code.

1. In the [Google Cloud console](https://console.cloud.google.com), create a project and enable the **Google Calendar API** (APIs & Services → Library).
2. Open **Google Auth Platform** and fill in **Branding**: app name, support address, home page, privacy policy.
3. Under **Audience**, choose **External**, then **Publish app** so that the status is **In production**. While it is **Testing**, only the test users you list can sign in, and a grant that includes the calendar ends after 7 days.
4. Under **Data Access**, add `openid`, `.../auth/userinfo.email`, `.../auth/userinfo.profile` and `https://www.googleapis.com/auth/calendar.events.owned.readonly`. Until Google has verified the app for the calendar, people see a warning that the app is unverified, and no more than 100 can sign in over the life of the project.
5. Under **Clients**, create one client of type **Android** for each signing certificate, all with the package name `io.github.norobb.longcut` and its SHA-1:
   - your own debug builds: `keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android`
   - the published APKs, release and debug alike: `keytool -list -v -keystore <release keystore>`, or `apksigner verify --print-certs longcut-X.Y.Z.apk`
   - Google Play: the app signing key certificate in the Play Console, not the upload key
6. For the iPhone, create a client of type **iOS** with the bundle ID `io.github.norobb.longcut` and put its client ID into `GOOGLE_CLIENT_ID` at the top of [`ios/App/Data/Google.swift`](../ios/App/Data/Google.swift). It is not a secret. While it is empty, the iPhone app does not offer the sign-in.
