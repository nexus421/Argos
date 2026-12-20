package bayern.kickner.argos.web

import java.util.*
import kotlin.random.Random

/**
 * @property sway Which of the three gaze paths in the CSS the eye follows.
 * @property gazeSeconds Length of that path.
 * @property blinkSeconds Time between two blinks.
 */
private class Eye(val x: Int, val y: Int, val scale: Double, val color: String, val sway: Int, val gazeSeconds: Double, val blinkSeconds: Double)

/** The centre eye first, it is also the first to turn red. All durations differ, so the eyes never move in step. */
private val EYES = listOf(
    Eye(50, 50, 1.8, "blue", 1, 13.7, 7.3),
    Eye(50, 18, 1.42, "teal", 2, 11.3, 5.9),
    Eye(81, 33, 1.42, "blue", 3, 16.9, 8.7),
    Eye(81, 67, 1.42, "teal", 1, 9.7, 6.7),
    Eye(50, 82, 1.42, "blue", 2, 14.9, 9.1),
    Eye(19, 67, 1.42, "teal", 3, 12.1, 5.3),
    Eye(19, 33, 1.42, "blue", 2, 17.3, 7.9)
)

private const val SHAPE = "M-10 .8C-6 -6 5 -7 10 0C5 5.6 -5 6.2 -10 .8Z"

private fun iris(name: String, inner: String, middle: String, outer: String) =
    """<radialGradient id="iris-$name"><stop offset=".25" stop-color="$inner"/><stop offset=".75" stop-color="$middle"/><stop offset="1" stop-color="$outer"/></radialGradient>"""

private val DEFS = "<defs>" +
    """<clipPath id="eye"><path d="$SHAPE"/></clipPath>""" +
    """<radialGradient id="white" cx=".5" cy=".55" r=".55"><stop offset=".35" stop-color="#f4f6fb"/><stop offset="1" stop-color="#a9b4cf"/></radialGradient>""" +
    iris("blue", "#8fc4ff", "#3d78e0", "#142a66") + iris("teal", "#9ff0dc", "#1f9e8c", "#0b3f45") + iris("red", "#ffb3a8", "#e8384f", "#5a0f1e") +
    "</defs>"

/**
 * The logo of the status page: the eyes of Argos Panoptes, animated with CSS only (classes `gaze-*` and `lid`). As many
 * eyes turn red as monitors are [down].
 *
 * The page reloads every 30 s and would show the same seconds of the animation each time. [random] starts every eye
 * somewhere else.
 */
internal fun renderEyes(down: Int, random: Random = Random.Default): String {
    val eyes = EYES.mapIndexed { index, eye -> eye.render(if (index < down) "red" else eye.color, random) }
    return """<svg class="eyes" viewBox="0 0 100 100" aria-hidden="true">$DEFS<rect width="100" height="100" rx="20" fill="#1a2142"/>${eyes.joinToString("")}</svg>"""
}

private fun Eye.render(color: String, random: Random): String {
    // A negative delay starts in the middle of the animation
    fun timing(seconds: Double) = String.format(Locale.ROOT, "animation-duration:%.1fs;animation-delay:-%.1fs", seconds, random.nextDouble(seconds))
    return """<g transform="translate($x $y) scale($scale)">""" +
        """<path d="M-9 -3.4C-5 -8.6 5 -9.4 9.6 -3.4" fill="none" stroke="#46538a" stroke-width=".7" stroke-linecap="round"/>""" +
        """<g clip-path="url(#eye)"><path d="$SHAPE" fill="url(#white)"/>""" +
        """<g class="gaze-$sway" style="${timing(gazeSeconds)}"><circle cy="-.4" r="4.9" fill="url(#iris-$color)"/>""" +
        """<circle cy="-.4" r="3.4" fill="none" stroke="#fff" stroke-width="2.4" stroke-dasharray=".28 .55" opacity=".35"/>""" +
        """<circle cy="-.4" r="2.1" fill="#05060a"/><ellipse cx="1.6" cy="-2.2" rx="1" ry=".75" fill="#fff" opacity=".95"/><circle cx="-1.5" cy="1.3" r=".45" fill="#fff" opacity=".5"/></g>""" +
        """<path d="M-11 -1C-6 -7 5 -8 11 -1C5 -4.6 -5 -4 -11 -1Z" fill="#05060a" opacity=".38"/>""" +
        """<g class="lid" style="${timing(blinkSeconds)}"><rect x="-12" y="-8" width="24" height="16" fill="#2b3560"/><path d="M-10 2C-5 6 5 5.4 10 .6" fill="none" stroke="#05060a"/></g></g>""" +
        """<path d="M-10 .8C-6 -6 5 -7 10 0" fill="none" stroke="#05060a" stroke-width="1.1" stroke-linecap="round"/></g>"""
}

/** Styles of [renderEyes]. Without animation the lids stay open. */
internal const val EYES_CSS = """
.eyes { display: block; flex-shrink: 0; width: 84px; height: 84px; }
.eyes .lid { transform: translateY(-15px); animation: lid infinite; }
.eyes .gaze-1 { animation: gaze-1 infinite ease-in-out; }
.eyes .gaze-2 { animation: gaze-2 infinite ease-in-out; }
.eyes .gaze-3 { animation: gaze-3 infinite ease-in-out; }
@keyframes lid { 0%, 60%, 64%, 94%, 100% { transform: translateY(-15px); } 62%, 96.5%, 97.5% { transform: translateY(0); } }
@keyframes gaze-1 { 0%, 14%, 100% { transform: translate(0, 0); } 17%, 38% { transform: translate(-2.7px, .3px); } 41%, 55% { transform: translate(1.2px, -.9px); } 58%, 83% { transform: translate(2.7px, .4px); } }
@keyframes gaze-2 { 0%, 22%, 100% { transform: translate(2.2px, .5px); } 25%, 33% { transform: translate(-.6px, .9px); } 36%, 64% { transform: translate(-2.7px, -.3px); } 67%, 90% { transform: translate(.2px, 0); } }
@keyframes gaze-3 { 0%, 9%, 100% { transform: translate(-1.6px, -.8px); } 12%, 41% { transform: translate(.3px, .2px); } 44%, 52% { transform: translate(2.7px, 0); } 55%, 71% { transform: translate(-2.5px, .6px); } 74%, 88% { transform: translate(1.4px, .8px); } }
"""
