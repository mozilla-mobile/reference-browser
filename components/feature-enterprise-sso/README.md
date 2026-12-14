# feature-enterprise-sso (prototype)

This module is a prototype of the enterprise SSO flow of the desktop Felt launcher
(`mozilla/enterprise-firefox`: `toolkit/components/felt/` and
`toolkit/components/enterprise/modules/ConsoleClient.sys.mjs`).

The module uses only android-components artifacts, AndroidX and Kotlin libraries.
Do not add a dependency on the reference-browser app. Then you can move the module to android-components.

## Flow

1. The application calls `EnterpriseSsoUseCases.beginSignIn()`. It gets the URL
   `<console>/sso/login?target=browser&email=…&deviceId=…&version=v2`.
2. The application opens the URL in an engine session. It attaches `EnterpriseSsoCallbackFeature` to that session.
3. The console sends the user to the identity provider (IdP). The IdP sends the user back to `<console>/sso/callback`.
4. A built-in web extension reads `<script id="token_data">` on the callback page and sends the text to the
   application. This does the work of `FeltWindowChild` on desktop.
5. The use cases accept the data only if the sender URL is the callback page of the console.
   Then `EnterpriseSsoMiddleware` sends the one-time token and the device posture to `POST /api/browser/sso/token`.
6. The store keeps the access token and the refresh token in memory only.
   `accessToken()` and `callConsole()` refresh the tokens before they expire.
   If a console call gets 401 or 403, the use cases refresh the tokens one time and send the call again.
7. If a refresh fails, the state changes to `Failed` with the type `Refresh`. The user must sign in again.

## State

The state is in an `EnterpriseStore` (android-components `lib-state`):

- `EnterpriseState.sso` is an `SsoState`:
  `SignedOut` → `AwaitingCallback` → `Redeeming` → `SignedIn` ⇄ `Refreshing`, or `Failed(reason, type)`.
- `EnterpriseAction` is the base action. `SsoAction` has the SSO actions.
- `EnterpriseSsoMiddleware` sends the network requests when the state changes to `Redeeming` or `Refreshing`,
  and dispatches the results.
- `ActionLogMiddleware` writes each dispatched action to `Log` with the tag `EnterpriseSsoAction`. It keeps no
  state. To show the actions, add a `LogSink` (the debug UI uses `EnterpriseSsoActionLogSink`).

The store runs the reducer and the middleware under one lock. The reducer enters `Redeeming` only from
`AwaitingCallback`, and `Refreshing` only from `SignedIn`. Thus only one redemption and one refresh can run at a
time, and no `Mutex` is necessary. A caller that asks for tokens during a refresh waits for that refresh
(`_feltRefreshPromise` on desktop). `Refreshing` has no session data: code that needs the session waits until the
refresh is complete.

The sign-out does not wait for a redemption or a refresh. It always ends the local session. If a request is in
progress, the console logout is not sent. When the result of the request arrives, a redemption result is ignored, but a
refresh result signs the user in again. Later, the sign-out will cancel the request.

## Differences from desktop Felt

| Item | Desktop Felt | This prototype |
|------|--------------|----------------|
| Sign-in window | Private window. All of its cookies are copied to the browser over IPC. | Normal engine session. The IdP cookies go directly into the normal cookie jar. |
| Callback reader | JSWindowActor `FeltWindowChild` | Built-in web extension with a content script |
| Refresh error that is not 401/403 | Ends the session (the code has a TODO) | The same: ends the session (`Failed`, type `Refresh`) |
| Device posture | Desktop data (Telemetry environment, EDR, disk encryption) | The same top-level keys with Android values, and an `android` key |
| Session lock (OSKeyStore) | Supported | Not in the prototype |

## Debug UI

In reference-browser, open **Settings > Developer tools > Enterprise SSO (prototype)**.

## Tests

- Unit tests: `./gradlew :feature-enterprise-sso:testDebugUnitTest`
- Mock console and IdP: `python3 tools/mock_console.py [--auto-approve]`.
  It has the same rules as the desktop mock in `testing/enterprise/felt_tests.py`.
- End-to-end test on a device or an emulator (run it from the repository root):

  ```
  ./gradlew :app:assembleDebug
  python3 -I components/feature-enterprise-sso/tools/e2e_test.py --serial emulator-5554
  ```
