## Shared Secrets and Reflection

## Design Goals

- Give another module, including a test module, access to a module's internals only through a narrow typed façade
	that the owning module controls, and never through reflection.

## Guidance

When defining a SharedSecrets façade or changing its module access, lazy load
`${CAT_PLUGIN_ROOT}/rules/include/common/reflection.md`, then `${CAT_PLUGIN_ROOT}/rules/include/java/reflection.md`.
Place each access interface and `<Topic>Secrets` façade in the owning module's `<module-base-package>.secrets` package.

In each `<Topic>Secrets` façade, hold each access interface in a plain static field named after the interface. Do not
make the field `volatile` or `final`:

```java
private static AccountAccess accountAccess;
```

Name the setter `set<Interface>`. It only assigns the field; it does not validate the argument, synchronize, or assert
that the field was unset:

```java
public static void setAccountAccess(AccountAccess access)
{
	accountAccess = access;
}
```

Name the getter `get<Interface>`. It reads the field once into a local variable of the interface's type. Only when that value is null does it
initialize the class that registers the accessor, read the field again, and throw an `AssertionError` naming that class
if the field is still null:

```java
public static AccountAccess getAccountAccess()
{
	AccountAccess access = accountAccess;
	if (access == null)
	{
		ensureClassInitialized(Account.class);
		access = accountAccess;
		if (access == null)
			throw new AssertionError(Account.class.getName() + " did not register AccountAccess");
	}
	return access;
}
```

Every getter initializes its owner through the façade's one private `ensureClassInitialized` helper, so no getter
repeats the initialization code:

```java
private static void ensureClassInitialized(Class<?> owner)
{
	try
	{
		MethodHandles.lookup().ensureInitialized(owner);
	}
	catch (IllegalAccessException e)
	{
		throw new AssertionError("Cannot initialize " + owner.getName(), e);
	}
}
```

Do not use reflection, including `Class.forName()`, `java.lang.reflect`, `java.lang.invoke` lookups, accessibility
overrides, or reflective member lookup/invocation. The sole exception is the
`MethodHandles.lookup().ensureInitialized()` call in a SharedSecrets façade's `ensureClassInitialized` helper. Do not
use reflection to bypass module boundaries, access private state, or create test-only seams.
