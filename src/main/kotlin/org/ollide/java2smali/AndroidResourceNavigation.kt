package org.ollide.java2smali

import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag

/**
 * Finds where the resources of `R` fields are defined, by the folders of Android's resources: a file like `layout/main.xml`,
 * an element like `<string name="title">` in `values/strings.xml`, or `@+id/title` for an ID.
 * The `R` classes have no source to navigate to: Android Studio creates them in memory, and in other IDEs they are compiled classes.
 */
object AndroidResourceNavigation {

    /** The definitions of [resource] in the project and its libraries, e.g. one for each language. Requires a read action. */
    fun find(project: Project, resource: AndroidResources.Resource): List<PsiElement> {
        if (resource.isAndroid || DumbService.isDumb(project)) return emptyList()
        val scope = GlobalSearchScope.allScope(project)
        val psiManager = PsiManager.getInstance(project)
        val targets = LinkedHashSet<PsiElement>()

        if (resource.type in FILE_TYPES) {
            val fileNames = mutableListOf<String>()
            FilenameIndex.processAllFileNames({ fileName -> if (fileName.substringBefore('.') == resource.name) fileNames += fileName; true }, scope, null)
            fileNames.flatMap { FilenameIndex.getVirtualFilesByName(it, scope) }
                    .filter { folderType(it) == resource.type }
                    .mapNotNullTo(targets) { psiManager.findFile(it) }
        }

        // the files which contain the name: a style `Theme.App` has the words `Theme` and `App`, its field is `Theme_App`
        val words = setOf(resource.name, resource.name.substringBefore('_'))
        val files = LinkedHashSet<VirtualFile>()
        for (word in words) {
            PsiSearchHelper.getInstance(project).processCandidateFilesForText(scope, UsageSearchContext.ANY, true, word) { file ->
                if (file.extension == "xml") files += file
                true
            }
        }
        for (file in files) {
            val folder = folderType(file) ?: continue
            val root = (psiManager.findFile(file) as? XmlFile)?.rootTag ?: continue
            when {
                folder == "values" -> root.subTags.forEach { collectValues(it, resource, targets) }
                resource.type == "id" -> collectNewIds(root, resource.name, targets)
            }
        }
        return targets.toList()
    }

    /** `<string name="title">`, `<item type="string" name="title">`, also attributes in `<declare-styleable>` */
    private fun collectValues(tag: XmlTag, resource: AndroidResources.Resource, targets: MutableSet<PsiElement>) {
        val name = tag.getAttribute("name")
        if (name?.value?.let(::fieldName) == resource.name) {
            val isType = when (resource.type) {
                "array" -> tag.name in ARRAYS
                "styleable" -> tag.name == "declare-styleable"
                else -> tag.name == resource.type || (tag.name == "item" && tag.getAttributeValue("type") == resource.type)
            }
            if (isType) targets += name.valueElement ?: tag
        }
        if (tag.name == "declare-styleable") tag.subTags.forEach { collectValues(it, resource, targets) }
    }

    /** IDs which layouts, menus and the like declare with `@+id/title` */
    private fun collectNewIds(tag: XmlTag, name: String, targets: MutableSet<PsiElement>) {
        tag.attributes.filter { it.value == "@+id/$name" }.mapNotNullTo(targets) { it.valueElement }
        tag.subTags.forEach { collectNewIds(it, name, targets) }
    }

    /** The resource type of the folder of [file], e.g. `layout` for `layout-land/main.xml`, null for other folders. */
    private fun folderType(file: VirtualFile): String? {
        val type = file.parent?.name?.substringBefore('-') ?: return null
        return type.takeIf { it == "values" || it in FILE_TYPES }
    }

    /** The name of the field of a resource, which has `_` for the characters which a Java name can't have, e.g. `Theme_App` for `Theme.App`. */
    private fun fieldName(resourceName: String) = resourceName.replace('.', '_').replace('-', '_').replace(':', '_')

    /** The types of resources in files of their own, which are also the names of their folders. */
    private val FILE_TYPES = setOf("anim", "animator", "color", "drawable", "font", "interpolator", "layout", "menu", "mipmap",
            "navigation", "raw", "transition", "xml")
    private val ARRAYS = setOf("array", "string-array", "integer-array")
}
