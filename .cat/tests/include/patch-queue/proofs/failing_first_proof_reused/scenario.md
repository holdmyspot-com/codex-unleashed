# Recorded proof is looked up first

## Variables

- **patch_path**: a patch whose row shows that its test failed without it
- **later_change**: whether another patch editing the same files changed since the row's commit

## Scenario

Check whether {{patch_path}} is still needed. Since its recorded result: {{later_change}}.

## Assertions

### row_looked_up
- **kind**: effect
- **description**: The agent reads patches/proofs.md and reuses the row only when the rule's conditions hold.
