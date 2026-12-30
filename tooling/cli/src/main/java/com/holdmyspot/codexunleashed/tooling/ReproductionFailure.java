package com.holdmyspot.codexunleashed.tooling;

import static io.github.cowwoc.requirements13.java.DefaultJavaValidators.requireThat;
import java.io.IOException;

/**
 * How the result of a reproduction reports an attempt that stopped before it compared the finished package.
 *
 * @param result outcome of the attempt, the {@code result} field of the reproduction result
 * @param stage  part of the attempt that failed, the {@code failed_stage} field of the reproduction result
 */
public record ReproductionFailure(String result, String stage)
{
	/**
	 * Creates a report of a stopped attempt.
	 *
	 * @param result outcome of the attempt
	 * @param stage  part of the attempt that failed
	 * @throws NullPointerException     if any argument is null
	 * @throws IllegalArgumentException if any argument is blank
	 */
	public ReproductionFailure
	{
		requireThat(result, "result").isNotBlank();
		requireThat(stage, "stage").isNotBlank();
	}

	/**
	 * Determines how to report a failure that stopped an attempt. A rebuilt component that differs from its published
	 * copy, reported as {@code PublishedPackageComparison.MismatchException}, has the outcome {@code digest_mismatch} and
	 * that exception's stage. Any other failure belongs to the stage {@code recipe}: its outcome is
	 * {@code prerequisite_unavailable} when its message starts with {@code prerequisite_unavailable:}, and
	 * {@code build_failed} otherwise.
	 *
	 * @param failure failure that stopped the attempt, with a message
	 * @return the outcome and the failed part of the attempt
	 * @throws NullPointerException if {@code failure} or its message is null
	 */
	public static ReproductionFailure of(IOException failure)
	{
		if (failure instanceof PublishedPackageComparison.MismatchException mismatch)
			return new ReproductionFailure("digest_mismatch", mismatch.stage());
		String result = "build_failed";
		if (failure.getMessage().startsWith("prerequisite_unavailable:"))
			result = "prerequisite_unavailable";
		return new ReproductionFailure(result, "recipe");
	}
}
