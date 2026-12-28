# curiousImages: UI and UX review

No code was changed. These come from reading the code and FXML and from test renders on JavaFX 11 in a Linux sandbox. I
did not click through the running app, so please confirm visual points on your machine.

## Fix first: can lose files or breaks

### U1. Duplicates deletes without asking

"Delete All", "Delete Marked" and the folder-duplicate equivalents act immediately. "Delete All" removes every copy,
including the last one. On drives without a recycle bin (many network and USB drives) this can be permanent. The normal
Delete action does ask, so the app is inconsistent.

**Suggestion:** use the same confirmation (count, size, folder), with a stronger warning when no copy will remain.

### U2. Duplicates screen can get out of step after an action

In `DuplicatesController` (lines 128 to 147, 352 to 382):

- It moves to the next group before the current one has been processed.
- It then reloads from a background thread, which JavaFX does not allow and which can fail at random.
- The handled group stays in the list, so "Previous" shows it again, with deleted files.

**Suggestion:** process in the background, then on the UI thread remove the group from the list and show the next.

### U3. Duplicates leaves leftovers behind

`DuplicateResolutionService` deletes database rows only. The normal delete also removes cached thumbnails and search
index entries (`MediaRecordRemover`). Use it in both places.

### U4. "Rescan library..." has a developer path built in

It opens with `D:\Programming\sample-data` (`LibraryController.onRescanMenuClicked`).

**Suggestion:** start empty or with the last used folder, or remove this item (see U6).

### U5. Cancelling the folder chooser raises an error

`ReScanLibraryController.onChoosePath` uses the result without checking for null (line 45). Also disable the confirm
button until the path is a real folder.

## Confusing or missing

### U6. Menu

- "Rescan library...", "Rescan existing roots..." and "Add files / folders..." overlap. Suggest **Add folders...** and *
  *Rescan...** only.
- **File > Close** and **Help > About** do nothing.

### U7. Little feedback while working

- The grid shows no loading indicator, so a slow folder or search looks like nothing happened, with the old content
  still visible.
- A search with no results only changes the counter to "0 medias". Show "No results for ..." in the grid area, and fix "
  medias" to "items".
- A failed search puts the raw exception message in the counter label.
- Many background tasks only write failures to the log. Show a short message when a user action fails.
- While thumbnails wait behind another job (performance P1), say so on the tiles or in the status bar.

### U8. Dark theme contrast

In the test render of "Add files" with theme-1 dark, the radio button and checkbox labels are almost invisible.
Full-screen view labels are also very dim.

**Suggestion:** set the text colour for `.radio-button` and `.check-box` in the dark theme, then check every dialog in
every theme.

### U9. Keyboard use

The grid supports Delete but not arrow-key movement, Enter to open, Ctrl+A or Esc to clear the selection. These are
expected in a photo app. Also give every dialog Esc to cancel and Enter to confirm; most have no cancel button set.

### U10. Things that are hard to discover

- Renaming in the tree is by double-click only. Add "Rename" (and F2) to the context menu.
- Videos open in the system player while photos open inside the app. Mark this on the tile.
- Many buttons have no tooltip. Icon-only buttons should all have one, including the shortcut.

### U11. Small things

- Manual face assignments are lost when a located file is merged with an existing entry. Either keep them or say so in
  the confirmation.
- There is no "Delete..." on a whole AI album or person node. Add it, or leave it out on purpose.

## Suggested order

1. U1, U2, U3 (file safety).
2. U4, U5, U6 (quick fixes).
3. U7, U8.
4. U9, U10, U11.

## Questions that would change the priorities

1. How many photos and videos do you have, and on what kind of drive (SSD, hard disk, network, USB)?
2. What feels slow or annoying to you today?
3. Should "Delete All" in Duplicates be allowed to remove the last copy at all?
