# Multiple open files — manual verification

This feature adds multi-select importing and an in-app tab strip. Each tab has an independent source buffer, dirty state and cursor position. Imported files are copied into CCC's private filesDir/projects folder so the editor does not depend on a temporary document-provider URI permission.

## Device test checklist

1. Use **Open files (multi-select)** and select two or more text/source files from Android Documents.
2. Verify CCC opens each selected file as a separate tab and activates the last imported file.
3. Tap an earlier tab and verify its own source is displayed; tap the other tabs and verify each source remains separate.
4. Edit the first file, switch to the second file, edit it, then switch back. Both unsaved buffers should still contain their separate edits and show an unsaved marker.
5. Move the caret in one file, switch tabs and return. The caret position should be restored for that open tab.
6. Open files with identical display names from different folders. CCC should create collision-safe names such as example_2.cpp rather than overwrite an existing project file.
7. Press Back to background CCC, then return or recreate the Activity. Dirty documents should be saved and the previously open tabs restored.
8. Long-press a dirty tab. **Save and close** should save its content before removing the tab; **Cancel** should keep it open.
9. Use **Close tab** in the action bar as an alternative to long-press. CCC must keep at least one editor tab open.
10. Open **Saved files** and choose a previously imported file. It should switch to the existing tab when already open, rather than creating a second tab or discarding its edits.
11. Export a file while it is active and verify the exported content matches that tab.
12. Run a program from a selected tab and verify CCC compiles the active file.

## Editor layout and action-bar checks

13. Show the output panel, then type in the editor. The output panel should collapse and the editor should take the freed space.
14. Tap **Output** to show the panel again, then tap it a second time to hide it manually.
15. Swipe the action bar horizontally and verify each command has a dedicated button; there should be no three-dot menu containing the editor actions.

## Scope

This feature is a multi-document editor, not yet a multi-translation-unit build system. **Run** compiles and executes the currently active source file, as it did before. Supporting projects that link several .cpp translation units would require a separate project/build configuration feature.
