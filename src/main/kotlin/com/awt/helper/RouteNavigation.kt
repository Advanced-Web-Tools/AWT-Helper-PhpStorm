package com.awt.helper

import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.PsiReferenceContributor
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.PsiReferenceRegistrar
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ProcessingContext
import com.intellij.util.Processor
import com.intellij.util.QueryExecutor
import com.jetbrains.php.PhpIndex
import com.jetbrains.php.lang.psi.elements.AssignmentExpression
import com.jetbrains.php.lang.psi.elements.Function
import com.jetbrains.php.lang.psi.elements.Method
import com.jetbrains.php.lang.psi.elements.MethodReference
import com.jetbrains.php.lang.psi.elements.NewExpression
import com.jetbrains.php.lang.psi.elements.ParameterList
import com.jetbrains.php.lang.psi.elements.ParenthesizedExpression
import com.jetbrains.php.lang.psi.elements.PhpClass
import com.jetbrains.php.lang.psi.elements.PhpTypedElement
import com.jetbrains.php.lang.psi.elements.StringLiteralExpression
import com.jetbrains.php.lang.psi.elements.UnaryExpression
import com.jetbrains.php.lang.psi.elements.Variable

class AwtRouteReferenceContributor : PsiReferenceContributor() {
    override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
        registrar.registerReferenceProvider(
            PlatformPatterns.psiElement(StringLiteralExpression::class.java),
            object : PsiReferenceProvider() {
                override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> {
                    val literal = element as StringLiteralExpression
                    if (DumbService.isDumb(element.project) || literal.identifier() == null) return PsiReference.EMPTY_ARRAY
                    val list = literal.parent as? ParameterList ?: return PsiReference.EMPTY_ARRAY
                    val call = list.parent
                    if (call is NewExpression && call.getParameter("action", 1) == literal && call.isAwtRouter() ||
                        call is MethodReference && call.name.equals("getController", true) &&
                        call.getParameter("name", 0) == literal && enclosingRouter(call) != null
                    ) {
                        val root = packageRoot(literal) ?: return PsiReference.EMPTY_ARRAY
                        return arrayOf(AwtRouteReference(literal, literal.valueRange, root))
                    }
                    return PsiReference.EMPTY_ARRAY
                }
            }
        )
    }
}

private class AwtRouteReference(
    literal: StringLiteralExpression,
    range: TextRange,
    private val packageRoot: VirtualFile
) : PsiReferenceBase<StringLiteralExpression>(literal, range, true) {
    override fun resolve(): PsiElement? {
        if (DumbService.isDumb(element.project)) return null
        val name = element.identifier() ?: return null
        return when (val call = element.parent?.parent) {
            is NewExpression -> controllerClass(call.getParameter("controller", 2), packageRoot)
                ?.findMethodByName(name)
            is MethodReference -> namedController(name, element, packageRoot)
            else -> null
        }
    }
}

class AwtRouteReferencesSearch : QueryExecutor<PsiReference, ReferencesSearch.SearchParameters> {
    override fun execute(parameters: ReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>): Boolean {
        val target = parameters.elementToSearch
        val name = when (target) {
            is Method -> target.name
            is PhpClass -> target.name
            else -> return true
        }
        if (!name.isNullOrEmpty() && packageRoot(target) != null) {
            parameters.optimizer.searchWord(name, parameters.effectiveSearchScope, UsageSearchContext.IN_STRINGS,
                false, target)
        }
        return true
    }
}

private fun enclosingRouter(call: MethodReference): NewExpression? {
    val params = call.parent as? ParameterList ?: return null
    val route = params.parent as? NewExpression ?: return null
    return route.takeIf { it.isAwtRouter() && it.getParameter("controller", 2) == call }
}

private fun NewExpression.isAwtRouter(): Boolean =
    classReference?.fqn.equals("\\router\\Router", ignoreCase = true)

private fun packageRoot(element: PsiElement): VirtualFile? =
    generateSequence(element.containingFile?.virtualFile?.parent) { it.parent }.firstOrNull {
        it.findChild("manifest.json")?.isDirectory == false && it.findChild("main.php")?.isDirectory == false
    }

private val phpIdentifier = Regex("""\\?[A-Za-z_][A-Za-z_0-9]*(?:\\[A-Za-z_][A-Za-z_0-9]*)*""")

private fun StringLiteralExpression.identifier(): String? = contents.takeIf(phpIdentifier::matches)

private fun namedController(name: String, context: PsiElement, root: VirtualFile): PhpClass? {
    val index = PhpIndex.getInstance(context.project)
    val classes = if ('\\' in name) index.getClassesByFQN("\\" + name.trimStart('\\'))
        else index.getClassesByName(name)
    return classes.filter {
        val file = it.containingFile?.virtualFile ?: return@filter false
        VfsUtilCore.isAncestor(root, file, true)
    }.singleOrNull()
}

private fun controllerClass(expression: PsiElement?, root: VirtualFile, depth: Int = 0): PhpClass? {
    if (expression == null || depth >= 8) return null
    when (expression) {
        is NewExpression -> return expression.classReference?.resolve() as? PhpClass
        is ParenthesizedExpression -> return controllerClass(expression.argument, root, depth + 1)
        is UnaryExpression -> if (expression.operation?.text.equals("clone", ignoreCase = true)) {
            return controllerClass(expression.value, root, depth + 1)
        }
        is MethodReference -> if (expression.name.equals("getController", ignoreCase = true)) {
            val literal = expression.getParameter("name", 0) as? StringLiteralExpression ?: return null
            val name = literal.identifier() ?: return null
            return namedController(name, expression, root)
        }
        is Variable -> {
            val function = PsiTreeUtil.getParentOfType(expression, Function::class.java)
            if (function != null) {
                val assignment = PsiTreeUtil.findChildrenOfType(function, AssignmentExpression::class.java)
                    .singleOrNull {
                        it.textOffset < expression.textOffset && (it.variable as? Variable)?.name == expression.name &&
                            PsiTreeUtil.getParentOfType(it, Function::class.java) == function
                    }
                if (assignment != null) {
                    controllerClass(assignment.value, root, depth + 1)?.let { return it }
                }
            }
        }
    }
    val type = (expression as? PhpTypedElement)?.globalType ?: return null
    val index = PhpIndex.getInstance(expression.project)
    return type.types.filter { it.startsWith("\\") && it !in listOf("\\controller\\Controller", "\\object\\ObjectFactory") }
        .flatMap(index::getClassesByFQN).distinct().singleOrNull()
}
