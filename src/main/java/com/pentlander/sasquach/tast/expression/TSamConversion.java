package com.pentlander.sasquach.tast.expression;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.type.Type;
import java.lang.constant.MethodTypeDesc;

/**
 * A SAM (Single Abstract Method) conversion node. Wraps a typed closure expression so that
 * codegen emits an {@code invokedynamic} to convert the {@code Func} into an instance of the
 * target SAM interface via {@code LambdaMetafactory}.
 */
public record TSamConversion(
    TypedExpression function,              // The typed Sasquach closure (TFunction → Func at runtime)
    Class<?> samInterface,                 // Target SAM interface (e.g., Runnable.class)
    String samMethodName,                  // SAM method name (e.g., "run")
    MethodTypeDesc erasedSamMethodType,    // Erased SAM method signature (e.g., ()Object for Callable)
    MethodTypeDesc instantiatedSamMethodType, // Concrete SAM method signature (e.g., ()String)
    Type type,                             // The ClassType of the SAM interface (satisfies TypedNode.type())
    Range range
) implements TypedExpression {}
