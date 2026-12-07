# Multiple open files — manual verification

This feature adds multi-select importing and an in-app tab strip. Each tab has an independent source buffer, dirty state and cursor position. Imported files are copied into CCC's private filesDir/projects folder so the editor does not depend on a temporary document-provider URI permission.

## Device test checklist

1. Tap the folder icon beside the file tabs, choose **Open files (multi-select)**, and select two or more text/source files from Android Documents.
2. Verify CCC opens each selected file as a separate tab and activates the last imported file.
3. Tap an earlier tab and verify its own source is displayed; tap the other tabs and verify each source remains separate.
4. Edit the first file, switch to the second file, edit it, then switch back. Both unsaved buffers should still contain their separate edits and show an unsaved marker.
5. Move the caret in one file, switch tabs and return. The caret position should be restored for that open tab.
6. Open files with identical display names from different folders. CCC should create collision-safe names such as example_2.cpp rather than overwrite an existing project file.
7. Press Back to background CCC, then return or recreate the Activity. Dirty documents should be saved and the previously open tabs restored.
8. Long-press a dirty tab. **Save and close** should save its content before removing the tab; **Cancel** should keep it open.
9. Tap the folder icon and choose **Close current tab** as an alternative to long-press. CCC must keep at least one editor tab open.
10. Tap the folder icon, open **Saved files**, and choose a previously imported file. It should switch to the existing tab when already open, rather than creating a second tab or discarding its edits.
11. Export a file while it is active and verify the exported content matches that tab.
12. Run a program from a selected tab and verify CCC compiles the active file.

## Editor layout and file-menu checks

13. Show the on-screen keyboard by tapping the source editor without typing. The output panel should hide immediately and the editor should expand. Dismiss the keyboard without changing text; the output panel should reappear.
14. With the keyboard open, tap **Run**. CCC should dismiss the keyboard and show the output panel for build/run logs; it must remain visible while the program runs.
15. Tap the folder icon and verify it contains New file, Saved files, Open files, Export to device, and Close current tab.
16. Verify those file-management actions are no longer duplicated in the three-dot menu, while Find & replace, Toolchain, Settings, SDL3, Clear output, and Reports remain available there.

## Scope

This feature is a multi-document editor, not yet a multi-translation-unit build system. **Run** compiles and executes the currently active source file, as it did before. Supporting projects that link several .cpp translation units would require a separate project/build configuration feature.
