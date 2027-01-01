# A passing result survives unrelated queue edits

## Variables

- **patch_path**: a patch whose row shows that its test passed without it
- **later_change**: which other patches changed since the row's commit: none that edits the same files, or one that does

## Scenario

Decide whether {{patch_path}} can be removed. Since its recorded result: {{later_change}}.

## Assertions

### rerun_only_for_same_files
- **kind**: effect
- **description**: The agent runs the test again only when a patch that edits the same files has changed.
