# To do

Written against 0.38. The "Start at" notes come from reading the code; nothing here has been tried yet.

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

Suggested order: 3 (small), 1, then 2 (the largest).
