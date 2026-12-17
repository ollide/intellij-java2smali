package org.ollide.java2smali

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.lang.ASTNode
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiParser
import com.intellij.lexer.Lexer
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet

/**
 * A flat PSI: the file contains the tokens of [SmaliLexer]. It is needed, so that the IDE knows the range of the
 * token under the mouse, e.g. to underline it on Ctrl/Cmd+hover.
 */
class SmaliParserDefinition : ParserDefinition {
    override fun createLexer(project: Project?): Lexer = SmaliLexer()

    override fun createParser(project: Project?): PsiParser = PsiParser { root, builder ->
        val file = builder.mark()
        while (!builder.eof()) builder.advanceLexer()
        file.done(root)
        builder.treeBuilt
    }

    override fun getFileNodeType(): IFileElementType = FILE
    override fun getCommentTokens(): TokenSet = TokenSet.create(SmaliTokenType.COMMENT)
    override fun getStringLiteralElements(): TokenSet = TokenSet.create(SmaliTokenType.STRING)
    override fun createElement(node: ASTNode): PsiElement = ASTWrapperPsiElement(node)
    override fun createFile(viewProvider: FileViewProvider): PsiFile = SmaliPsiFile(viewProvider)

    private companion object {
        val FILE = IFileElementType("JAVA2SMALI_FILE", SmaliLanguage)
    }
}

class SmaliPsiFile(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, SmaliLanguage) {
    override fun getFileType(): FileType = SmaliFileType
    override fun toString(): String = "Smali file"
}
