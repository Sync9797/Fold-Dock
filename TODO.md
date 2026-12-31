# To do

Written against 0.38. The "Start at" notes come from reading the code; nothing here has been tried yet, unless an item says so.

No release until the desktop is back. Everything so far is on the branch `claude/glass-exceptions`.

## 1. Large folders: a (…) button and pages

- [ ] When a large folder on the home screen is full, its last icon is a **(…)** button that opens the folder.
- [ ] An open folder shows 3x3 apps at a time. With more than nine, swipe sideways to the next page.

Start at:
- `FolderTile` in `Views.kt`. A full folder already ends in a small preview of the remaining apps, which opens the folder. Swap that preview for the (…) icon.
- `openFolder` in `HomeActivity.kt`. It is one `SortGrid` that scrolls up and down, and needs pages instead.
- Check that rearranging apps, and dragging one out, still work across pages. The "Folder columns" setting (`Prefs.folderCols`) has to fit in with 3x3 too.

## 2. Split screen from the launcher, inner screen: app left, home screen right

- [ ] Choosing split screen for an app opens it on the left straight away.
- [ ] The right half shows the cover screen's home screen, to pick the second app from.
- [ ] On the cover screen, choosing split screen still opens the app list to pick the second app, as now.

Start at:
- `pickSplit` in `HomeActivity.kt`, which opens the app list on both screens today.
- `SplitActivity.kt` and `Apps.launchSplit` in `Core.kt`, which need both apps up front.
- Find out first: Android may not let the real home screen sit in one half of a split. If so, the right half needs a normal activity that draws the cover layout.

## 3. Split screen on the cover screen: top and bottom

**Built, not yet confirmed on the Fold 5.** The upright cover screen now asks for top and bottom, and choosing Split view with the app list open says to tap a second app. From the app list it opened top and bottom on a plain Android emulator. Not tried: the taskbar, and whether Samsung goes along with it.

- [ ] Bug: the split screen button does nothing useful on the cover screen of the Fold 5, which is too narrow for left and right. Put the apps top and bottom there.

To reproduce: on the cover screen, hold an app and tap **Split view**. Nothing happens. The reporter's explanation is that it tries to go left and right.

There are three ways in, and they don't do the same thing. Try each one:
- **Held on the home screen:** `pickSplit` should open the app list with "Open beside ..." and split only after a second app is picked.
- **Held in the app list:** also `pickSplit`, but the list is already open, so only the search hint changes. That can look like nothing happened, on either screen. If so, it needs a clear "pick the second app" message as well.
- **Held in the taskbar or its app list:** `TaskbarService.split` splits with the open app straight away, so here the direction is the likely cause.

Start at:
- `Apps.launchSplit` in `Core.kt`. The button passes no side (`side = 0`), so the phone chooses. Likely fix: use `SplitActivity.BOTTOM` when `side` is 0 and `!c.isInner`.
- This also covers split screen from the taskbar (`TaskbarService.split`) and app pairs with no set direction. Look at what `Pairs.kt` does with "columns" on the cover screen too.
- Test on the Fold 5 itself.

## 4. Dynamic Glass: leave out some apps

**Built, not yet tried on any device.** Settings, Experimental, Dynamic Glass, "Off in some apps".

- [ ] Fold and unfold with a chosen app open, both ways. Look for a flash of glass just as the screens switch.
- [ ] The same with a chosen app in one half of a split, and with an app that isn't chosen.

## 5. Peek mode

- [ ] On the home screen, opening the shut phone just a crack (as soon as it can be told) shows a black or dark ambient glass screen with a clock and recent notifications.

Start at:
- `Hinge.kt` for noticing the crack. The exact angle needs Shizuku. Without it, Samsung only says shut, half open or flat, so the first few degrees are a guess from the motion sensor and compass. Find out how small a crack the Fold 5 can tell reliably, and that picking the phone up or tilting it doesn't set it off.
- `DeskClock.kt` and `DeskFace.kt` for the clock. `DeskStand` already opens the desk clock by itself, never over an app. Peek is meant for a smaller angle, so decide which of the two wins as the phone opens further.
- `FoldGlass.kt` for the dark glass look. Dynamic Glass reacts to the same movement and has to stay away while peeking.
- `DotsService.kt` for the notifications. Today it only keeps which apps have one, never what they say. Showing text means reading it at that moment, keeping it in memory only, and updating those promises.

To decide:
- Black, dark glass, or a setting for both?
- Notifications as app icons only, or with sender and text? With text, follow Android's setting for hiding sensitive content.
- How does it end? Suggestion: shutting the phone goes back to the home screen, opening it further goes on to the inner screen, and a tap closes it.
- Also from the lock screen, or only the home screen as asked?

It should be a setting that is off by default, under Experimental.

Suggested order: test 3 and 4, then 1, 5 and 2. For 5, measure the hinge first, as the rest depends on it.
