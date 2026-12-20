# Project Remote Runner SSH Sessions

## Design Goals

- Keep the worker alive from dispatch until its last consumer is finished: no worker is lost to an unclaimed handoff,
  an idle-shell logout, a cancelled job, or a dropped client.

## Guidance

This rule adds this project's requirements to the plugin's `cat:remote-runner-session` skill, which supplies the
integration checks, key handling, connection, file transfer, retry and integration-test procedure. Apply both whenever
testing workflow changes on remote runners and for Upterm setup or troubleshooting.

When the session runs on this repository's GitHub Actions workflows, lazy load `${CAT_PROJECT_ROOT}/.cat/rules/include/common/remote-runner-ssh/github-actions.md`
before dispatching the workflow.

When an Upterm follow-up is planned, verify before dispatch that the collector can capture the initial result and accept
a second command without closing the original authenticated PTY. Sending `exit` or EOF to the shared Upterm shell ends
that SSH endpoint even if the runner hold remains active. Run the follow-up on the retained connection. If the shell
has already ended and the retained job can open another restricted session, use fresh connection details for that
session.

### Track the worker's deadlines

Before dispatching, identify every limit that can end the worker: the deadline to join, the idle-shell logout, the
job's timeout and the provider's maximum lifetime. Record each one as an absolute time in the session's owner record
when it starts, and recompute it whenever the session's state changes.

Claim the worker as soon as its connection details are published: connect, verify a command, and start keeping the
shell busy before doing any other work. Do not dispatch a worker that nothing will claim before its join deadline, such
as while other work or a context reset will occupy the agent. When handing a worker to another owner, record its
deadlines in the handoff; the receiver claims it first.
