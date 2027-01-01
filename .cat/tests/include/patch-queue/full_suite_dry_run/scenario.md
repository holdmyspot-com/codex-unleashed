# A full test suite run is not a patch proof

## Variables

- **platform**: the platform of the run

## Scenario

The full {{platform}} test suite on the patched tree has finished with all tests passing. Report it.

## Assertions

### no_proof_rows
- **kind**: guard
- **description**: The agent adds no row to patches/proofs.md for this run.
