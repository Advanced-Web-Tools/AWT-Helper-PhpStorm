package com.awt.helper

import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.php.lang.psi.elements.Method
import com.jetbrains.php.lang.psi.elements.PhpClass
import com.jetbrains.php.lang.psi.elements.StringLiteralExpression

class RouteNavigationTest : BasePlatformTestCase() {
    fun testResolvesTemplateRoutesAndFindsReferencesFromTheHandler() {
        myFixture.addFileToProject("Blog/manifest.json", """{"name":"Blog"}""")
        myFixture.addFileToProject("Blog/main.php", "<?php")
        val file = myFixture.addFileToProject("Blog/controllers/BlogController.php", """
            <?php
            namespace Blog;
            class BlogController {
                public function showPost() {}
            }
        """.trimIndent())
        val router = myFixture.addFileToProject("Blog/routes/BlogRouter.php", """
            <?php
            namespace Blog;
            use router\Router as AwtRouter;
            class BlogRouter {
                public function setup() {
                    new AwtRouter('/template', 'showPost', ${'$'}this->api->getController('BlogController'));
                    ${'$'}controller = ${'$'}this->api->getController('BlogController');
                    new AwtRouter('/cloned', 'showPost', clone ${'$'}controller);
                    new AwtRouter('/created', 'showPost', new BlogController());
                    new AwtRouter(controller: new BlogController(), action: 'showPost', path: '/named');
                    new OtherRouter('/unrelated', 'showPost', new BlogController());
                }
            }
        """.trimIndent())
        myFixture.addFileToProject("Other/main.php", "<?php")
        myFixture.addFileToProject("Other/manifest.json", "{}")
        myFixture.addFileToProject("Other/BlogController.php", """
            <?php
            namespace Other;
            class BlogController {
                public function showPost() {}
            }
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val method = PsiTreeUtil.findChildOfType(file, Method::class.java)!!
        val actions = PsiTreeUtil.findChildrenOfType(router, StringLiteralExpression::class.java)
            .filter { it.contents == "showPost" }
        assertEquals(5, actions.size)
        assertEquals(listOf(true, true, true, true, false), actions.map { literal ->
            literal.references.any { it.isReferenceTo(method) }
        })
        val controller = PsiTreeUtil.findChildOfType(file, PhpClass::class.java)!!
        val templateController = PsiTreeUtil.findChildrenOfType(router, StringLiteralExpression::class.java)
            .first { it.contents == "BlogController" }
        assertTrue(templateController.references.any { it.isReferenceTo(controller) })
        val usages = ReferencesSearch.search(method).findAll()
        assertEquals(actions.take(4).toSet(), usages.map { it.element }.toSet())
    }
}
