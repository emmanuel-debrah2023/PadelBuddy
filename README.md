# PadelBuddy

On-device padel tracking and coaching for Android and iOS, built with Kotlin Multiplatform and Compose Multiplatform.

## Modules

| Module | Holds |
|---|---|
| `androidApp`, `iosApp` | Platform entry points |
| `shared` | App root UI and the iOS framework |
| `core` | Game format, court geometry and other domain types |
| `social` | Groups, sessions, matches, ratings (domain) |
| `sync` | Supabase client; later the offline upload queue |
| `feature:social` | Social screens |

ML, tracking and stats modules get added when that work starts.

## Build

    ./gradlew :androidApp:assembleDebug jvmTest

For iOS, open `iosApp/iosApp.xcodeproj` in Xcode.

## Database

Schema changes live in `supabase/migrations`, with pgTAP tests in `supabase/tests`. The Database workflow rebuilds a local stack from migrations and runs them on every change. See the privacy and consent model (ADR-012) for the rules the tests enforce. Dev project ref: `dxfivvuhvbwmtwbkzqeg`.

Rebuild a linked dev project from migrations (this wipes its data):

    npx supabase link --project-ref dxfivvuhvbwmtwbkzqeg
    npx supabase db reset --linked

## Credits

Build setup and the iOS project are adapted from JetBrains' [KMP-App-Template](https://github.com/Kotlin/KMP-App-Template) (Apache 2.0, see `licenses/`).
