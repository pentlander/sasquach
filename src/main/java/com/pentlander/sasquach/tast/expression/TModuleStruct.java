package com.pentlander.sasquach.tast.expression;

import static java.util.Objects.requireNonNull;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.SourcePath;
import com.pentlander.sasquach.name.QualifiedModuleName;
import com.pentlander.sasquach.name.UnqualifiedName;

import com.pentlander.sasquach.tast.TNamedFunction;
import com.pentlander.sasquach.type.FunctionType;
import com.pentlander.sasquach.type.StructType;
import com.pentlander.sasquach.type.Type;
import io.soabase.recordbuilder.core.RecordBuilder;
import java.util.LinkedHashMap;
import java.util.List;

@RecordBuilder
public record TModuleStruct(QualifiedModuleName name, List<TypeDef> typeDefs,
                            List<TField> fields, List<TNamedFunction> functions,
                            List<DerivedFunc> derivedFunctions, Range range) implements
    TStruct {
  public TModuleStruct {
    requireNonNull(name);
    requireNonNull(typeDefs);
    requireNonNull(fields, "fields");
    requireNonNull(functions, "functions");
    derivedFunctions = derivedFunctions != null ? derivedFunctions : List.of();
    requireNonNull(range, "range");
  }

  @Override
  public StructType structType() {
    var fieldTypes = new LinkedHashMap<UnqualifiedName, Type>();
    functions().forEach(func -> fieldTypes.put(func.name(), func.type()));
    fields().forEach(field -> fieldTypes.put(field.name(), field.type()));
    derivedFunctions().forEach(df -> fieldTypes.put(df.functionName(), df.functionType()));

    return new StructType(name().toQualifiedTypeName(), fieldTypes);
  }

  public record TypeDef(Type type, SourcePath sourcePath) {}

  /**
   * A function derived via {@code ..Trait.derive[T]()} spread.
   * Contains all info needed for codegen to emit invokedynamic.
   *
   * @param traitName the trait being derived (e.g. "Eq", "ToString")
   * @param functionName the produced function name (e.g. "equals", "toString")
   * @param functionType the function type with concrete types (e.g. fn(Person, Person) -> Boolean)
   * @param targetType the type being derived for
   * @param fieldNames field names of the target struct type
   * @param providerModules module providing each field's trait impl (e.g. std/Int, main/Main)
   */
  public record DerivedFunc(String traitName, UnqualifiedName functionName,
                            FunctionType functionType, Type targetType,
                            String[] fieldNames, QualifiedModuleName[] providerModules) {}
}
