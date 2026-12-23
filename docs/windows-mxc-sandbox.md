# Protecting files with the Windows MXC sandbox

These instructions apply to Windows with the MXC sandbox selected in `config.toml`:

```toml
[windows]
sandbox = "mxc"
```

A permission profile limits the command that runs under it. It does not limit other programs on the computer, including
other harnesses and Codex commands that run with broader access. Such a program can copy, link or move protected data to
a place that a restricted command can read. The instructions below close the known ways for that to happen; they do not
give complete isolation from programs with broader access.

## Give commands with different permissions separate folders

A shared writable folder lets a command that can read a secret put a copy of it, or a hard link to it, where a command
that cannot read the secret can reach it. Start each in its own project folder.

For example, run the session that may read deployment keys in `C:\work\deploy`, and the session that must not in
`C:\work\app`:

```toml
# Profile for the session in C:\work\app: it cannot read the deployment keys.
default_permissions = "app"

[permissions.app]
extends = ":workspace"

[permissions.app.filesystem]
'C:\work\deploy' = "deny"
```

MXC gives each sandboxed command its own `TEMP` and `TMP` folder, so temporary files need no setting of their own.

## Align permissions on folders that commands share

When two profiles work in the same folder tree, give them the same `deny` and `read` entries. A file that one profile
protects and another may rewrite is not protected: the second profile's commands can copy it to a readable name.

```toml
[permissions.build]
extends = ":workspace"

[permissions.build.filesystem.":workspace_roots"]
".env" = "deny"

[permissions.test]
extends = ":workspace"

[permissions.test.filesystem.":workspace_roots"]
".env" = "deny"
```

Select one with `default_permissions`. If the two need different protections, give each its own tree instead.

## Keep protected paths in place while commands run

A permission entry names a path. If a program moves a protected file or one of the folders that contain it, the file
appears under a path that no entry names. Stop the affected commands, move the folders, update the paths in the profile,
and then start the commands again. Coordinate with other tools and harnesses that reorganize the same folders.

Inside a writable folder, this distribution also stops sandboxed commands from renaming or deleting the folders that
lead to a protected path, so that a command cannot replace the protected path itself. As a result, a command cannot
create a new entry directly in such a folder; it can still write inside that folder's other subfolders. For example, with
`".env" = "deny"` in the project folder, commands can write under `src\` but cannot create a new file directly beside
`.env`.

A protected path that does not exist yet has no such protection until the next command starts after it was created.
