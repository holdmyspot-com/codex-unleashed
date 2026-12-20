## Java Testing

## Design Goals

- Use the project's Java test framework and assertion API.

## Guidance

Use TestNG to discover and run tests. Use Requirements.java `requireThat()` validators for assertions; do not use TestNG
assertion helpers.

### Exceptions

For an expected exception, use TestNG's `expectedExceptions` and, when relevant, `expectedExceptionsMessageRegExp`. The
regular expression matches the complete message, so wrap a substring in `.*`. For an accepting case, call the method
directly; an unexpected exception fails the test.

### Isolation and Testability

Do not replace JVM-global streams or read production environment state in a Java test. Test production logic by calling
Java classes directly.

Do not use `Thread.sleep()` in tests; trigger the required condition directly.

Make every test double model only the collaborator behavior that the test claims to observe. For example, a test that
checks an outgoing protocol request may supply request and response streams, but it must not invent process-tree,
shutdown, retry, or ownership behavior merely to make an unrelated production cleanup path run. Use a collaborator
whose ordinary lifecycle already satisfies that cleanup, or add a narrow owned seam. A lifecycle test is different: it
may model lifecycle behavior because the test must exercise and assert that behavior directly.

### Meaningful Assertions

Use typed validators rather than derived booleans:

```java
requireThat(path, "path").isRegularFile();
requireThat(result.output(), "output").contains("expected text");
```

Keep test fixtures in a dedicated fixture directory when they are shared or non-trivial.
