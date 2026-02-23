package com.pentlander.sasquach.ast.expression;

import com.pentlander.sasquach.Range;

import com.pentlander.sasquach.ast.Argument;
import com.pentlander.sasquach.ast.id.Id;
import com.pentlander.sasquach.ast.typenode.TypeNode;
import java.util.List;

public record LocalFunctionCall(Id functionId, List<TypeNode> typeArguments, List<Argument> arguments,
                                Range range) implements FunctionCall {
  public LocalFunctionCall(Id functionId, List<Argument> arguments, Range range) {
    this(functionId, List.of(), arguments, range);
  }

  @Override
  public String toPrettyString() {
    return functionId.name() + argumentsToPrettyString();
  }
}
