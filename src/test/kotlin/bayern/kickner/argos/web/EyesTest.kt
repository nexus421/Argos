package bayern.kickner.argos.web

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.random.Random

private fun redEyes(down: Int) = Regex("url\\(#iris-red\\)").findAll(renderEyes(down)).count()

class EyesTest : FunSpec({

    test("as many eyes are red as monitors are down, at most all seven") {
        listOf(0, 1, 3, 7, 12).map { redEyes(it) } shouldBe listOf(0, 1, 3, 7, 7)
    }

    test("every page load starts the animation somewhere else") {
        renderEyes(0, Random(1)) shouldNotBe renderEyes(0, Random(2))
    }

    test("the timings are valid CSS in every locale") {
        java.util.Locale.setDefault(java.util.Locale.GERMANY)
        Regex("""animation-duration:[\d.]+s;animation-delay:-[\d.]+s"""").findAll(renderEyes(0)).count() shouldBe 14
    }
})
