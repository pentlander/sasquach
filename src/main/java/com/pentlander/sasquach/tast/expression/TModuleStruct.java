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
import java.lang.constant.ClassDesc;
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
    requireNonNull(derivedFunctions);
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
   * @param functionName the produced function name (e.g. equals, toString)
   * @param functionType the function type with concrete types (e.g. fn(Shape, Shape) -> Boolean)
   * @param deriveTarget struct or sum type target with per-variant field info
   */
  public record DerivedFunc(UnqualifiedName functionName,
                            FunctionType functionType,
                            DeriveTarget deriveTarget) {}

  /** Target type info for derive codegen. */
  public sealed interface DeriveTarget {
    /** Derive for a plain struct type. */
    record StructTarget(Type targetType,
                        List<UnqualifiedName> fieldNames,
                        List<QualifiedModuleName> providerModules) implements DeriveTarget {}

    /** Derive for a sum type — per-variant field info. */
    record SumTarget(Type targetType,
                     List<VariantDeriveInfo> variants) implements DeriveTarget {}
  }

  /**
   * Per-variant info for sum type derives.
   *
   * @param variantClassDesc the JVM class of the variant
   * @param variantName the variant name (e.g. Circle, Rect)
   * @param fieldNames field names (empty for singletons)
   * @param providerModules provider module for each field
   */
  public record VariantDeriveInfo(ClassDesc variantClassDesc,
                                  UnqualifiedName variantName,
                                  List<UnqualifiedName> fieldNames,
                                  List<QualifiedModuleName> providerModules) {}
}
