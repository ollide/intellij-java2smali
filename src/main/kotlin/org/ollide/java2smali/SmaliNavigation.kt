package org.ollide.java2smali

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.FakePsiElement
import com.intellij.psi.util.ClassUtil

/** What a token of the smali code refers to. */
sealed interface SmaliReference {
    /** @param descriptor of a class, e.g. `Lcom/example/Foo;` */
    data class Type(val descriptor: String) : SmaliReference

    /** @param owner descriptor of the class, null if unknown */
    data class Method(val owner: String?, val name: String, val signature: String) : SmaliReference

    data class Field(val owner: String?, val name: String, val type: String) : SmaliReference

    data class Label(val name: String) : SmaliReference

    data class Register(val name: String) : SmaliReference

    companion object {
        private val SIGNATURE = Regex("""^\([^)]*\)\S+""")
        private val OWNER = Regex("""(\[*L[^;\s]+;)->$""")

        fun at(model: SmaliModel, offset: Int): SmaliReference? {
            val text = model.text
            val token = SmaliLexer.tokenAt(text, offset) ?: return null
            val tokenText = token.text(text)
            val rest = text.substring(token.end, token.lineEnd)
            val owner by lazy {
                OWNER.find(text.substring(token.lineStart, token.start))?.groupValues?.get(1) ?: model.classAt(offset)?.descriptor
            }
            return when (token.type) {
                SmaliTokenType.TYPE -> {
                    var position = token.start
                    SmaliTypes.parseDescriptors(tokenText).firstNotNullOfOrNull { descriptor ->
                        val element = descriptor.trimStart('[')
                        val isAtOffset = offset < position + descriptor.length
                        position += descriptor.length
                        if (isAtOffset) element.takeIf { it.startsWith("L") }.let { Type(it ?: return null) } else null
                    }
                }
                SmaliTokenType.METHOD -> SIGNATURE.find(rest)?.let { Method(owner, tokenText, it.value) }
                SmaliTokenType.FIELD -> if (rest.startsWith(":")) Field(owner, tokenText, rest.substring(1).substringBefore(' ')) else null
                SmaliTokenType.LABEL -> Label(tokenText)
                SmaliTokenType.REGISTER -> Register(tokenText)
                else -> null
            }
        }
    }
}

object SmaliNavigation {

    /** Offset of the target in the smali code, null if it isn't part of it or if [offset] is the target itself. */
    fun findInSmali(model: SmaliModel, offset: Int, reference: SmaliReference): Int? {
        val target = when (reference) {
            is SmaliReference.Type -> model.findClass(reference.descriptor)?.declaration
            is SmaliReference.Method -> reference.owner?.let { model.findClass(it) }?.members
                    ?.firstOrNull { it.kind == SmaliModel.MemberKind.METHOD && it.name == reference.name && it.descriptor == reference.signature }
                    ?.start
            is SmaliReference.Field -> reference.owner?.let { model.findClass(it) }?.members
                    ?.firstOrNull { it.kind == SmaliModel.MemberKind.FIELD && it.name == reference.name }
                    ?.start
            is SmaliReference.Label -> findLabel(model, offset, reference.name)
            is SmaliReference.Register -> null
        } ?: return null
        val text = model.text
        val isSameLine = text.lastIndexOf('\n', target - 1) == text.lastIndexOf('\n', offset - 1)
        return if (isSameLine) null else target + text.substring(target).takeWhile { it == ' ' }.length
    }

    private fun findLabel(model: SmaliModel, offset: Int, label: String): Int? {
        val method = model.memberAt(offset) ?: return null
        var lineStart = method.start
        for (line in model.text.substring(method.start, method.end).lineSequence()) {
            if (line.trim() == label) return lineStart
            lineStart += line.length + 1
        }
        return null
    }

    /** The declaration in the sources or libraries of the project. Requires a read action. */
    fun findInProject(project: Project, reference: SmaliReference): PsiElement? {
        val owner = when (reference) {
            is SmaliReference.Type -> reference.descriptor
            is SmaliReference.Method -> reference.owner
            is SmaliReference.Field -> reference.owner
            else -> null
        } ?: return null
        val psiClass = findClass(project, owner) ?: return null
        val target: PsiElement = when (reference) {
            is SmaliReference.Method -> findMethod(psiClass, reference) ?: psiClass
            is SmaliReference.Field -> psiClass.findFieldByName(reference.name, true) ?: psiClass
            else -> psiClass
        }
        return target.navigationElement
    }

    private fun findClass(project: Project, descriptor: String): PsiClass? {
        if (!descriptor.startsWith("L") || !descriptor.endsWith(";")) return null
        val jvmName = descriptor.substring(1, descriptor.length - 1).replace('/', '.')
        return ClassUtil.findPsiClassByJVMName(PsiManager.getInstance(project), jvmName)
    }

    private fun findMethod(psiClass: PsiClass, reference: SmaliReference.Method): PsiElement? {
        val candidates = when (reference.name) {
            "<clinit>" -> return null
            "<init>" -> psiClass.constructors.toList()
            else -> psiClass.findMethodsByName(reference.name, true).toList()
        }
        val parameters = SmaliTypes.parseDescriptors(reference.signature.substringAfter('(').substringBefore(')'))
                .map { simpleName(SmaliTypes.javaName(it)) }
        val sameCount = candidates.filter { it.parameterList.parametersCount == parameters.size }
        // the exact signature doesn't match if types can't be resolved, e.g. without a JDK
        return candidates.firstOrNull { ClassUtil.getAsmMethodSignature(it) == reference.signature }
                ?: sameCount.firstOrNull { method -> method.parameterList.parameters.map { simpleName(it.type.canonicalText) } == parameters }
                ?: sameCount.firstOrNull()
                ?: candidates.firstOrNull()
    }

    /** `java.util.List<String>[]` → `List[]` */
    private fun simpleName(type: String): String {
        val dimensions = type.substringAfterLast('>', type).count { it == '[' }
        return type.substringBefore('<').substringBefore('[').substringAfterLast('.').substringAfterLast('$') + "[]".repeat(dimensions)
    }

    /** Ranges of the register or label at [offset] within its method. A register is found under both of its names. */
    fun findOccurrences(model: SmaliModel, offset: Int): List<TextRange> {
        val reference = SmaliReference.at(model, offset) ?: return emptyList()
        val method = model.memberAt(offset)?.takeIf { it.kind == SmaliModel.MemberKind.METHOD } ?: return emptyList()
        val names = when (reference) {
            is SmaliReference.Register -> setOfNotNull(reference.name, SmaliMethod.at(model, offset)?.alias(reference.name))
            is SmaliReference.Label -> setOf(reference.name)
            else -> return emptyList()
        }
        val type = if (reference is SmaliReference.Register) SmaliTokenType.REGISTER else SmaliTokenType.LABEL
        return SmaliLexer.tokens(model.text, method.start, method.end)
                .filter { it.type == type && it.text(model.text) in names }
                .map { TextRange(it.start, it.end) }
                .toList()
    }
}

/** Ctrl/Cmd+click and Go to Declaration in the smali editor. */
class SmaliGotoDeclarationHandler : GotoDeclarationHandler {

    override fun getGotoDeclarationTargets(sourceElement: PsiElement?, offset: Int, editor: Editor): Array<PsiElement>? {
        val project = editor.project ?: return null
        val file = FileDocumentManager.getInstance().getFile(editor.document) as? SmaliVirtualFile ?: return null
        val reference = SmaliReference.at(file.model, offset) ?: return null

        SmaliNavigation.findInSmali(file.model, offset, reference)?.let { target ->
            val psiFile = PsiManager.getInstance(project).findFile(file) ?: return null
            return arrayOf(SmaliOffsetTarget(psiFile, target))
        }
        // the field of an R class leads to its resource
        if (reference is SmaliReference.Field) {
            val resource = reference.owner?.let { AndroidResources.resource(it, reference.name, reference.type) }
            val resources = resource?.let { AndroidResourceNavigation.find(project, it) }.orEmpty()
            if (resources.isNotEmpty()) return resources.toTypedArray()
        }
        return SmaliNavigation.findInProject(project, reference)?.let { arrayOf(it) }
    }

    /** A position in the smali code, it has no PSI element of its own. */
    private class SmaliOffsetTarget(private val file: PsiFile, private val offset: Int) : FakePsiElement() {
        override fun getParent(): PsiElement = file
        override fun getContainingFile(): PsiFile = file
        override fun getTextOffset(): Int = offset
        override fun canNavigate(): Boolean = true
        override fun canNavigateToSource(): Boolean = true
        override fun navigate(requestFocus: Boolean) {
            OpenFileDescriptor(file.project, file.viewProvider.virtualFile, offset).navigate(requestFocus)
        }
    }
}
