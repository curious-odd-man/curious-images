# Deletion of images
 
1. Deletion of images
   1. TreeView button
   2. Remove main menu delete button - is it even implemented?
   3. delete key press
   4. selected photos context menu
2. Confirmation dialog showing number of items and size to be deleted and path to containing directory
3. Deletion moves items to recycle bin
4. Delete album button must be in a treeview context menu, it should not be near view switch buttons.

## Scenario that did not work as expected

1. deleted folder in windows explorer
2. Open app
3. Navigate to deleted folder
4. Folder still present and shows thumbnails.
5. Run rescan all current folders
6. Navigate to deleted folder
7. Folder still present and shows thumbnails.

Expected: 
1. After step 7 or after attempt to view file full screen - it is clearly seen that files no longer present on file system
2. The context menu has 2 options
   1. Locate files - opens windows dialog to select folder that will be scanned recursively in attempt to locate those files. All other files are ignored.
   2. Delete from library - deletes all related information from library.

Don't guess, ask questions.

# Performance review

Conduct performance review and suggest improvements for usability and performance.
Create an md files with recommendations.
Also look at UI UX fixes that may be necessary.

# Icons for buttons, actions etc

Suggest icons (ikonli?) to be used in buttons, actions, menus etc...