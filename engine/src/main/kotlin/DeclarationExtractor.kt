/**
 * Copyright (C) 2026 Peter Paul Bakker, Stokpop Software Solutions
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package nl.stokpop.typemapper.engine

import nl.stokpop.typemapper.model.*

import org.jetbrains.kotlin.com.intellij.psi.PsiComment
import org.jetbrains.kotlin.com.intellij.psi.PsiWhiteSpace
import org.jetbrains.kotlin.descriptors.TypeAliasDescriptor
import org.jetbrains.kotlin.descriptors.annotations.Annotations
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.types.AbbreviatedType
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.psiUtil.allChildren
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

/** Name of the synthetic variable the compiler creates for a destructuring declaration. */
private const val DESTRUCTURING_NAME = "<destruct>"

/**
 * Returns the start offset of a declaration, skipping any leading KDoc comment.
 * Uses [KtDeclaration.modifierList] when present, otherwise the first child that
 * is not KDoc, a comment or whitespace, then [KtNamedDeclaration.nameIdentifier]
 * as a final fallback. All children are considered, including leaf tokens such as
 * the `val` keyword: `PsiElement.children` skips leaves, which made a property
 * start at its type reference or initializer.
 */
private fun KtDeclaration.startOffsetSkippingKdoc(): Int =
    modifierList?.textRange?.startOffset
        ?: allChildren.firstOrNull { it !is KDoc && it !is PsiComment && it !is PsiWhiteSpace }?.textRange?.startOffset
        ?: (this as? org.jetbrains.kotlin.psi.KtNamedDeclaration)?.nameIdentifier?.textRange?.startOffset
        ?: textRange.startOffset

/**
 * Builds the typealias resolution chain starting from [descriptor].
 * Returns a list: [aliasFqn, ..., concreteFqn].
 * Iterates one step at a time via underlyingType to capture intermediate aliases.
 */
private fun buildAliasChain(descriptor: TypeAliasDescriptor, imports: List<String> = emptyList()): List<String> {
    val chain = mutableListOf(descriptor.fqNameSafe.asString())
    var current: TypeAliasDescriptor = descriptor
    while (true) {
        val underlying = current.underlyingType
        // An AbbreviatedType wraps a typealias application; abbreviation carries the alias descriptor.
        val unwrapped = underlying.unwrap()
        val nextAlias: TypeAliasDescriptor? = when (unwrapped) {
            is AbbreviatedType -> unwrapped.abbreviation.constructor.declarationDescriptor as? TypeAliasDescriptor
            else               -> unwrapped.constructor.declarationDescriptor as? TypeAliasDescriptor
        }
        if (nextAlias != null) {
            chain.add(nextAlias.fqNameSafe.asString())
            current = nextAlias
        } else {
            chain.add(underlying.toFqString(imports))
            break
        }
    }
    return chain
}

private fun Annotations.toAstList(): List<AnnotationAst> =
    mapNotNull { ann ->
        val fqn = ann.fqName?.asString() ?: return@mapNotNull null
        AnnotationAst(
            fqName = fqn,
            arguments = ann.allValueArguments.values.map { it.toString() },
        )
    }

/** Extracts all typed declarations from a single [KtFile] via [BindingContext]. */
fun extractDeclarations(ktFile: KtFile, bindingContext: BindingContext, imports: List<String> = emptyList()): List<DeclarationAst> {
    val declarations = mutableListOf<DeclarationAst>()
    val doc = ktFile.viewProvider.document

    fun lineOf(offset: Int) = (doc?.getLineNumber(offset) ?: 0) + 1
    fun colOf(offset: Int): Int {
        val line = doc?.getLineNumber(offset) ?: return 1
        return offset - (doc.getLineStartOffset(line)) + 1
    }
    // endOffset is exclusive; clamp to the last actual character so line calc is correct.
    fun endLineOf(endOffset: Int) = lineOf((endOffset - 1).coerceAtLeast(0))
    fun endColOf(endOffset: Int) = colOf((endOffset - 1).coerceAtLeast(0))

    ktFile.accept(object : KtTreeVisitorVoid() {

        override fun visitEnumEntry(enumEntry: KtEnumEntry) {
            super.visitEnumEntry(enumEntry)
            val descriptor = bindingContext[BindingContext.CLASS, enumEntry] ?: return
            val offset = enumEntry.startOffsetSkippingKdoc()
            declarations.add(
                DeclarationAst(
                    kind = DeclarationKind.ENUM_ENTRY,
                    name = enumEntry.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    type = TypeAst(
                        fqName = descriptor.containingDeclaration.fqNameSafe.asString(),
                        simpleName = descriptor.containingDeclaration.name.asString(),
                    ),
                    annotations = descriptor.annotations.toAstList(),
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(enumEntry.textRange.endOffset),
                    endColumn = endColOf(enumEntry.textRange.endOffset),
                )
            )
        }

        override fun visitClass(klass: KtClass) {
            super.visitClass(klass)
            if (klass is KtEnumEntry) {
                return  // handled by visitEnumEntry
            }
            val descriptor = bindingContext[BindingContext.CLASS, klass] ?: return
            val offset = klass.startOffsetSkippingKdoc()
            val kind = when {
                klass.isEnum()       -> DeclarationKind.ENUM
                klass.isInterface()  -> DeclarationKind.INTERFACE
                klass.isAnnotation() -> DeclarationKind.ANNOTATION
                klass.isData()       -> DeclarationKind.DATA_CLASS
                klass.isSealed()     -> DeclarationKind.SEALED_CLASS
                klass.isValue()      -> DeclarationKind.VALUE_CLASS
                else                 -> DeclarationKind.CLASS
            }
            val superTypes = descriptor.typeConstructor.supertypes
                .map { it.toFqString(imports).substringBefore('?') }
            val textualSuperTypes = klass.superTypeListEntries
                .mapNotNull { it.typeReference?.text?.substringBefore('<')?.trim() }
            declarations.add(
                DeclarationAst(
                    kind = kind,
                    name = klass.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    annotations = descriptor.annotations.toAstList(),
                    superTypes = superTypes,
                    textualSuperTypes = textualSuperTypes,
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(klass.textRange.endOffset),
                    endColumn = endColOf(klass.textRange.endOffset),
                )
            )
        }

        override fun visitObjectDeclaration(declaration: KtObjectDeclaration) {
            super.visitObjectDeclaration(declaration)
            val descriptor = bindingContext[BindingContext.CLASS, declaration] ?: return
            val offset = declaration.startOffsetSkippingKdoc()
            val superTypes = descriptor.typeConstructor.supertypes
                .map { it.toFqString(imports).substringBefore('?') }
            val textualSuperTypes = declaration.superTypeListEntries
                .mapNotNull { it.typeReference?.text?.substringBefore('<')?.trim() }
            declarations.add(
                DeclarationAst(
                    kind = when {
                        declaration.isCompanion() -> DeclarationKind.COMPANION_OBJECT
                        declaration.isData()      -> DeclarationKind.DATA_OBJECT
                        else                      -> DeclarationKind.OBJECT
                    },
                    name = declaration.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    annotations = descriptor.annotations.toAstList(),
                    superTypes = superTypes,
                    textualSuperTypes = textualSuperTypes,
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(declaration.textRange.endOffset),
                    endColumn = endColOf(declaration.textRange.endOffset),
                )
            )
        }

        // Primary constructor val/var parameters become class properties;
        // lambda parameters, explicitly typed { x: Foo -> ... } or inferred { x -> ... }, also captured here.
        override fun visitParameter(parameter: KtParameter) {
            super.visitParameter(parameter)
            val offset = parameter.textRange.startOffset
            when {
                parameter.hasValOrVar() -> {
                    val descriptor = bindingContext[BindingContext.PRIMARY_CONSTRUCTOR_PARAMETER, parameter] ?: return
                    declarations.add(DeclarationAst(
                        kind = DeclarationKind.PROPERTY,
                        name = parameter.name ?: "<anonymous>",
                        fqName = descriptor.fqNameSafe.asString(),
                        containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                        type = descriptor.type.toTypeAst(imports),
                        line = lineOf(offset), column = colOf(offset),
                        endLine = endLineOf(parameter.textRange.endOffset),
                        endColumn = endColOf(parameter.textRange.endOffset),
                    ))
                }
                // Skip an untyped destructuring parameter "{ (a, b) -> }": it has no name of its
                // own and its components are emitted as DESTRUCTURED_VARIABLE entries.
                parameter.parent?.parent is KtFunctionLiteral &&
                    (parameter.typeReference != null || parameter.destructuringDeclaration == null) -> {
                    val descriptor = bindingContext[BindingContext.VALUE_PARAMETER, parameter] ?: return
                    declarations.add(DeclarationAst(
                        kind = DeclarationKind.LAMBDA_PARAMETER,
                        name = parameter.name ?: "<anonymous>",
                        fqName = descriptor.fqNameSafe.asString(),
                        containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                        type = descriptor.type.toTypeAst(imports),
                        line = lineOf(offset), column = colOf(offset),
                        endLine = endLineOf(parameter.textRange.endOffset),
                        endColumn = endColOf(parameter.textRange.endOffset),
                    ))
                }
                // for-loop and catch params handled by visitForExpression / visitCatchSection;
                // named function params already included in the function's parameters list.
            }
        }

        override fun visitForExpression(expression: KtForExpression) {
            super.visitForExpression(expression)
            val param = expression.loopParameter ?: return
            // a destructuring loop is emitted as DESTRUCTURING_DECLARATION by visitDestructuringDeclaration
            if (param.destructuringDeclaration != null) {
                return
            }
            val descriptor = bindingContext[BindingContext.VALUE_PARAMETER, param] ?: return
            val offset = param.textRange.startOffset
            declarations.add(
                DeclarationAst(
                    kind = DeclarationKind.FOR_LOOP_VARIABLE,
                    name = param.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    type = descriptor.type.toTypeAst(imports),
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(param.textRange.endOffset),
                    endColumn = endColOf(param.textRange.endOffset),
                )
            )
        }

        // catch (e: IOException) — exception variable
        override fun visitCatchSection(catchClause: KtCatchClause) {
            super.visitCatchSection(catchClause)
            val param = catchClause.catchParameter ?: return
            val descriptor = bindingContext[BindingContext.VALUE_PARAMETER, param] ?: return
            val offset = param.textRange.startOffset
            declarations.add(
                DeclarationAst(
                    kind = DeclarationKind.CATCH_VARIABLE,
                    name = param.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    type = descriptor.type.toTypeAst(imports),
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(param.textRange.endOffset),
                    endColumn = endColOf(param.textRange.endOffset),
                )
            )
        }

        // val (a, b) = pair, for ((a, b) in pairs), { (a, b) -> } — the pattern as a whole
        override fun visitDestructuringDeclaration(destructuringDeclaration: KtDestructuringDeclaration) {
            super.visitDestructuringDeclaration(destructuringDeclaration)
            val parameter = destructuringDeclaration.parent as? KtParameter
            val type = if (parameter != null) {
                bindingContext[BindingContext.VALUE_PARAMETER, parameter]?.type
            } else {
                destructuringDeclaration.initializer?.let { bindingContext.getType(it) }
            } ?: return
            val containing = destructuringDeclaration.entries
                .firstNotNullOfOrNull { bindingContext[BindingContext.VARIABLE, it] }
                ?.containingDeclaration?.fqNameSafe?.asString() ?: ""
            val startOffset = destructuringDeclaration.lPar?.textRange?.startOffset
                ?: destructuringDeclaration.textRange.startOffset
            val endOffset = destructuringDeclaration.rPar?.textRange?.endOffset
                ?: destructuringDeclaration.textRange.endOffset
            declarations.add(
                DeclarationAst(
                    kind = DeclarationKind.DESTRUCTURING_DECLARATION,
                    name = DESTRUCTURING_NAME,
                    fqName = if (containing.isEmpty()) DESTRUCTURING_NAME else "$containing.$DESTRUCTURING_NAME",
                    containingDeclaration = containing,
                    type = type.toTypeAst(imports),
                    line = lineOf(startOffset), column = colOf(startOffset),
                    endLine = endLineOf(endOffset),
                    endColumn = endColOf(endOffset),
                )
            )
        }

        // val (a, b) = pair — destructuring entries
        override fun visitDestructuringDeclarationEntry(entry: KtDestructuringDeclarationEntry) {
            super.visitDestructuringDeclarationEntry(entry)
            val descriptor = bindingContext[BindingContext.VARIABLE, entry] ?: return
            val offset = entry.textRange.startOffset
            declarations.add(
                DeclarationAst(
                    kind = DeclarationKind.DESTRUCTURED_VARIABLE,
                    name = entry.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    type = descriptor.type.toTypeAst(imports),
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(entry.textRange.endOffset),
                    endColumn = endColOf(entry.textRange.endOffset),
                )
            )
        }

        // typealias Foo = Bar<Baz>
        override fun visitTypeAlias(typeAlias: KtTypeAlias) {
            super.visitTypeAlias(typeAlias)
            val descriptor = bindingContext[BindingContext.TYPE_ALIAS, typeAlias] ?: return
            val offset = typeAlias.startOffsetSkippingKdoc()
            declarations.add(
                DeclarationAst(
                    kind = DeclarationKind.TYPEALIAS,
                    name = typeAlias.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    type = descriptor.expandedType.toTypeAst(imports),
                    typeAliasChain = buildAliasChain(descriptor, imports),
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(typeAlias.textRange.endOffset),
                    endColumn = endColOf(typeAlias.textRange.endOffset),
                )
            )
        }

        // primary constructor Foo(x: Foo, val y: Bar): all its parameters, also those that are not a property
        override fun visitPrimaryConstructor(constructor: KtPrimaryConstructor) {
            super.visitPrimaryConstructor(constructor)
            addConstructor(constructor)
        }

        // secondary constructor(x: Foo, y: Bar)
        override fun visitSecondaryConstructor(constructor: KtSecondaryConstructor) {
            super.visitSecondaryConstructor(constructor)
            addConstructor(constructor)
        }

        private fun addConstructor(constructor: KtConstructor<*>) {
            val descriptor = bindingContext[BindingContext.CONSTRUCTOR, constructor] ?: return
            val offset = constructor.startOffsetSkippingKdoc()
            declarations.add(
                DeclarationAst(
                    kind = DeclarationKind.CONSTRUCTOR,
                    name = constructor.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    returnType = descriptor.returnType.toTypeAst(imports),
                    parameters = descriptor.valueParameters.map { p ->
                        ParameterAst(name = p.name.asString(), type = p.type.toTypeAst(imports))
                    },
                    annotations = descriptor.annotations.toAstList(),
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(constructor.textRange.endOffset),
                    endColumn = endColOf(constructor.textRange.endOffset),
                )
            )
        }

        override fun visitNamedFunction(function: KtNamedFunction) {
            super.visitNamedFunction(function)
            val descriptor = bindingContext[BindingContext.FUNCTION, function] ?: return
            val offset = function.startOffsetSkippingKdoc()
            declarations.add(
                DeclarationAst(
                    kind = DeclarationKind.FUNCTION,
                    name = function.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    returnType = descriptor.returnType?.toTypeAst(imports),
                    parameters = descriptor.valueParameters.map { p ->
                        ParameterAst(name = p.name.asString(), type = p.type.toTypeAst(imports))
                    },
                    annotations = descriptor.annotations.toAstList(),
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(function.textRange.endOffset),
                    endColumn = endColOf(function.textRange.endOffset),
                )
            )
        }

        override fun visitProperty(property: KtProperty) {
            super.visitProperty(property)
            val descriptor = bindingContext[BindingContext.VARIABLE, property] ?: return
            val offset = property.startOffsetSkippingKdoc()
            declarations.add(
                DeclarationAst(
                    kind = DeclarationKind.PROPERTY,
                    name = property.name ?: "<anonymous>",
                    fqName = descriptor.fqNameSafe.asString(),
                    containingDeclaration = descriptor.containingDeclaration.fqNameSafe.asString(),
                    type = descriptor.type.toTypeAst(imports),
                    line = lineOf(offset), column = colOf(offset),
                    endLine = endLineOf(property.textRange.endOffset),
                    endColumn = endColOf(property.textRange.endOffset),
                )
            )
        }
    })

    return declarations
}
