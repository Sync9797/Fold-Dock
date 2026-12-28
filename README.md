# FoldDock

Android launcher with its own taskbar, for foldables whose maker ties the taskbar to the stock launcher.

## Install and update

Get `FoldDock.apk` from the [latest release](https://github.com/Sync9797/Fold-Dock/releases/latest). After that, either works:

- **In the app:** FoldDock settings, Updates.
- **Obtainium:** add `https://github.com/Sync9797/Fold-Dock` as an app. Every version is a normal release with one APK, tagged with its version.

## Build and install

    export JAVA_HOME=/usr/lib/jvm/java-21-openjdk   # Gradle 9.6 + AGP 9.5 are tested here with JDK 21
    ./gradlew assembleDebug
    adb install -r app/build/outputs/apk/debug/app-debug.apk

Open "FoldDock settings" and work through Setup.

## How the taskbar opens

`TaskbarService` is an accessibility service (the only way for a normal app to draw reliably over
others). It puts an invisible strip on the bottom edge:

- **Just above the gesture bar**: belongs to FoldDock. Short swipe = taskbar, long swipe = home. Taps are replayed to the app below.
- **The very bottom edge**: belongs to Android. FoldDock sees the start of the swipe, then loses it, and
  shows the taskbar only if the same app gets focus back.

It cannot read or see the screen (`canRetrieveWindowContent=false`, no screenshots). Dynamic Glass, an experiment that is off by default, is a separate service with its own switch. It takes a picture of the screen when the phone is folded or unfolded, keeps it in memory only, and drops it when the screen goes off. With notification access, the desk clock shows what music plays. That is not kept or sent either. Contacts are only read if you turn them on for the app search, and stay on the phone. The internet is only used to look for updates on GitHub.

It works with any default launcher: Settings → Just the taskbar. FoldDock doesn't have to be the home app.

Dragging an app out of the taskbar or its app list opens it in split view (drop on a side) or a
pop-up window (drop in the middle).

## Files

| File | What |
| --- | --- |
| `TaskbarService.kt` | Edge strip, taskbar, all-apps panel, dragging apps out |
| `DropZones.kt` | The drop areas shown while dragging |
| `SplitActivity.kt` | Gets two apps into split screen |
| `HomeActivity.kt` | Home pages, dock, search bar, folders, widgets, drag and drop |
| `WidgetFrame.kt` | Handles for widgets and folders, fine positioning, layers |
| `HomeEdit.kt` | Pinching in or holding an empty spot: page cards, the default page, adding pages, shortcuts |
| `Widgets.kt` | The widget host shared by home screen and taskbar |
| `PinActivity.kt` | Adding widgets from inside other apps |
| `AppEdit.kt` | Renaming an app or changing its icon |
| `Sheet.kt` | The panel settings sit in |
| `DrawerView.kt` | App list: scrolling or pages, tabs, search |
| `DrawerFolders.kt` | Folders in the drawer, kept in a row above the apps |
| `SortGrid.kt` | Rearranging apps inside an open folder |
| `Sections.kt` | Drawer sections and the on-device sorter that fills them |
| `WidgetStack.kt` | Several widgets in one spot, swiped sideways |
| `AppMenu.kt` | The menu for holding an app: shortcuts and actions |
| `SettingsActivity.kt` | Settings categories, search, icon preview, page manager |
| `Backup.kt` | Saves and restores settings, layouts, widgets and own icons as one JSON file |
| `Resize.kt` | The sliders shown under the home screen while it is resized |
| `Glass.kt` | Samsung's own blur, where the phone has it |
| `FoldGlass.kt` | Experiment: the screen as frosted glass while folding, in a service of its own |
| `SectionSlide.kt` | One section of the app list sliding out while the next slides in |
| `Hinge.kt` | How far the phone is open, from the public sensor, the gyroscope, the compass and, through Shizuku, the system log and the list of sensor readings |
| `DeskClock.kt` | The desk clock, its quick settings button, and opening it when the phone is put down half open |
| `DeskFace.kt` | The styles of the desk clock |
| `ThreeRow.kt` | Three apps, two at a time, with the third as a tab at the edge |
| `Pairs.kt` | App pairs, two to four apps behind one icon, and Samsung's three-way split |
| `ShizukuHelp.kt` | Asks Shizuku for the permissions that split and the repair need |
| `Repair.kt` | Turns the taskbar's switch off and on again when Android has stopped it |
| `SwipeUp.kt` | A second action for each icon, by swiping up on it |
| `Finds.kt` | Contacts, app shortcuts and phone settings in the app search |
| `AutoBackup.kt` | Backups saved by themselves to a chosen folder |
| `LetterWave.kt` | The letters along the right edge of all apps |
| `Pins.kt` | Shortcuts other apps put on the home screen |
| `WhatsNew.kt` | Tells what changed after an update |
| `Updater.kt` | Finds new versions on GitHub and installs them. The only use of the internet |
| `AiSelect.kt` | Finding and opening Samsung's AI Select |
| `Smart.kt` | Calculator, Discover, Google, DuckDuckGo and Samsung Finder launching |
| `Icons.kt` | Icon shapes, icon packs, themed icons |
| `Core.kt` | App list, saved layouts, mirroring, preferences |

## Known limits

- Android has no public way to choose the split direction (side by side or stacked). App pairs use an undocumented option that Samsung phones read; others choose for themselves.
- Samsung's three-way split needs the `DUMP` and `PACKAGE_USAGE_STATS` permissions, which only Shizuku or `adb` can grant. FoldDock uses them for that, and to notice splits it didn't open itself, so they can be among the recent apps. Without them, the third app floats, and only splits opened from FoldDock are listed.
- Android sometimes stops an accessibility service while its switch stays on. With `WRITE_SECURE_SETTINGS`, granted the same way, FoldDock can turn its own switch off and on again. It is used for nothing else.
- Pop-up windows need the phone to support freeform windows. Samsung does; stock Android has it off.
- Google only lets system launchers place Discover inside a home page, so it opens as its own screen.
- Samsung doesn't document how to open AI Select either. FoldDock looks through Samsung Capture's shortcuts, services and screens for it, and the Taskbar settings let you pick one.
- Samsung doesn't document how to open Finder. Since One UI 6 it is a search screen inside One UI Home, so that is tried first. If it fails, pick a screen under Search and Google, or use Copy Finder details there.
- Samsung only tells apps when the phone is shut, half open or flat. In between, Dynamic Glass goes by the gyroscope, which is an estimate and can't tell folding from turning the whole phone. Shizuku can give the exact angle if the phone's system log or list of sensor readings has it, which isn't documented and may differ per phone. It stays away on the lock screen and over apps that don't allow screenshots.
- The drawer blur uses Android's window blur, which some phones turn off, for example in power saving.

## Credits and licences

FoldDock is built with AndroidX, Kotlin, kotlinx.coroutines, Guava's ListenableFuture and some Material icons (Apache 2.0), and the Shizuku API (MIT).
Their licences ship with the app, in [`licenses.txt`](app/src/main/assets/licenses.txt), and are shown under Settings → Updates.

These public projects showed how One UI behaves where Samsung doesn't document it: [MultiTasker](https://github.com/JustBuddy/multitasker) for the split screen
commands, [sesl-androidx](https://github.com/tribalfs/sesl-androidx) for the blur, and [duo-open](https://github.com/marcoazeem/duo-open),
[duo-open-for-galaxy](https://github.com/OrangeHubX/duo-open-for-galaxy) and [duo-fold-live](https://github.com/joeconsorti/duo-fold-live) for the hinge and the look of Dynamic Glass. No code was taken from any of them.

Google, DuckDuckGo, Samsung and other names and logos belong to their owners. FoldDock is not made or endorsed by them.

Debug with `adb logcat -s FoldDock`.
