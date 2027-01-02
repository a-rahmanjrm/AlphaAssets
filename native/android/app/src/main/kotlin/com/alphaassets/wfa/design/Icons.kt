package com.alphaassets.wfa.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The web app's own icons, drawn as lines. */
object Icons {
    val wallet = icon("M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1 -2 2h-16a2 2 0 0 1 -2 -2v-10a2 2 0 0 1 2 -2zM2 10L22 10")
    /** The wallet itself, where [wallet] is a card in it. */
    val purse = icon("M18 9V6a1 1 0 0 0-1-1H5a2 2 0 0 0 0 4h15a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1H5a2 2 0 0 1-2-2V7M17 14h.01")
    val bank = icon("M3 21h18M5 21V10m5 11V10m4 11V10m5 11V10M3 10l9-6 9 6H3z")
    val certificate = icon("M4 4h16v11H4zM8 8h8M8 11h5M13 16a3 3 0 1 0 6 0a3 3 0 1 0 -6 0zM14.5 18.5l-.5 3.5 2-1 2 1-.5-3.5")
    val call = icon("M5 3h4l2 5-3 2a12 12 0 0 0 6 6l2-3 5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 5a2 2 0 0 1 2-2z")
    val bills = icon("M9 5H7a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2M10 3h4a1 1 0 0 1 1 1v2a1 1 0 0 1 -1 1h-4a1 1 0 0 1 -1 -1v-2a1 1 0 0 1 1 -1zM9 12L15 12M9 16L13 16")
    val debts = icon("M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2M5 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0zM23 21v-2a4 4 0 0 0-3-3.87M16 3.13a4 4 0 0 1 0 7.75")
    val installment = icon("M5 4h14a2 2 0 0 1 2 2v13a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-13a2 2 0 0 1 2 -2zM16 2v4M8 2v4M3 10h18M8 14h2M14 14h2M8 18h2")
    val donation = icon("M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z")
    val gold = icon("M6 9h12l3 10H3zM9 5h6l1.5 4h-9z")
    val goal = icon("M12 2l3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2z")
    val life = icon("M3 20h18M5 14h2a1 1 0 0 1 1 1v4a1 1 0 0 1 -1 1h-2a1 1 0 0 1 -1 -1v-4a1 1 0 0 1 1 -1zM11 10h2a1 1 0 0 1 1 1v8a1 1 0 0 1 -1 1h-2a1 1 0 0 1 -1 -1v-8a1 1 0 0 1 1 -1zM17 5h2a1 1 0 0 1 1 1v13a1 1 0 0 1 -1 1h-2a1 1 0 0 1 -1 -1v-13a1 1 0 0 1 1 -1z")
    val nextMonth = icon("M5 4h14a2 2 0 0 1 2 2v13a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-13a2 2 0 0 1 2 -2zM16 2v4M8 2v4M3 10h18M10 13l3 2.5L10 18", true)
    val paycheck = icon("M4 7h16a2 2 0 0 1 2 2v9a2 2 0 0 1 -2 2h-16a2 2 0 0 1 -2 -2v-9a2 2 0 0 1 2 -2zM8 7V5a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v2M2 12.5h20M12 11.5v2.5")
    val messages = icon("M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2zM8 9L16 9M8 13L13 13")
    val spending = icon("M4 2v20l3-2 3 2 2-2 2 2 3-2 3 2V2l-3 2-3-2-2 2-2-2-3 2zM8 9h8M8 13h5")
    val loan = icon("M3 7h13a4 4 0 0 1 0 8H8M11 12L8 15L11 18M21 21H3M6 4a1 1 0 1 0 2 0a1 1 0 1 0 -2 0z")
    val marriage = icon("M12 21s-8-4.35-8-10.2A4.3 4.3 0 0 1 12 7.2a4.3 4.3 0 0 1 8 3.6C20 16.65 12 21 12 21Z")
    val reports = icon("M4 20V4M4 20h16M9 12h1a1 1 0 0 1 1 1v3a1 1 0 0 1 -1 1h-1a1 1 0 0 1 -1 -1v-3a1 1 0 0 1 1 -1zM14 8h1a1 1 0 0 1 1 1v7a1 1 0 0 1 -1 1h-1a1 1 0 0 1 -1 -1v-7a1 1 0 0 1 1 -1zM19 5h1a1 1 0 0 1 1 1v10a1 1 0 0 1 -1 1h-1a1 1 0 0 1 -1 -1v-10a1 1 0 0 1 1 -1z")
    val log = icon("M22 12h-4l-3 9L9 3l-3 9H2")
    val speech = icon("M5 8l6 6M4 14l6-6 2-3M2 5h12M7 2h1M22 22l-5-10-5 10M14 18h6")
    val globe = icon("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0zM3 12h18M12 3c3 3 3 15 0 18M12 3c-3 3-3 15 0 18")
    val bell = icon("M18 8a6 6 0 0 0-12 0c0 7-3 8-3 8h18s-3-1-3-8M10.5 20a2 2 0 0 0 3 0")
    val person = icon("M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2M8 7a4 4 0 1 0 8 0a4 4 0 1 0 -8 0z")
    val plus = icon("M12 5v14M5 12h14")
    val menu = icon("M4 7h16M4 12h16M4 17h16")
    val minus = icon("M5 12h14")
    val check = icon("M5 12.5l4.5 4.5L19 7.5")
    /** Something to look at: an exclamation mark. */
    val look = icon("M12 5.5v8M12 18v.01")
    val close = icon("M6 6l12 12M18 6L6 18")
    val right = icon("M9 5l7 7-7 7", true)
    val left = icon("M15 5l-7 7 7 7", true)
    val down = icon("M5 9l7 7 7-7")
    val up = icon("M5 15l7-7 7 7")
    val back = icon("M20 12H5M11 5l-7 7 7 7", true)
    val del = icon("M21 5H9l-6 7 6 7h12a1 1 0 0 0 1-1V6a1 1 0 0 0-1-1zM12 9.5l5 5M17 9.5l-5 5")
    /** The three ways the bills are laid out. */
    val asCards = icon("M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z")
    val asCompact = icon("M4 5h7v3H4zM13 5h7v3h-7zM4 10.5h7v3H4zM13 10.5h7v3h-7zM4 16h7v3H4zM13 16h7v3h-7z")
    val asList = icon("M9 6h11M9 12h11M9 18h11M4.5 6v.01M4.5 12v.01M4.5 18v.01", true)
    val clock = icon("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0zM12 7v5l3.5 2")
    val search = icon("M4 11a7 7 0 1 0 14 0a7 7 0 1 0 -14 0M20 20l-4-4")
    /** Money that goes away from the person, and money that comes to them. */
    val gave = icon("M7 17L17 7M9 7h8v8")
    val got = icon("M17 7L7 17M15 17H7V9")
    val note = icon("M5 4h14v12l-5 5H5zM14 21v-5h5")
    val edit = icon("M4 20h4L19 9l-4-4L4 16v4zM13.5 6.5l4 4")
    val cash = icon("M4 6h16a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2h-16a2 2 0 0 1 -2 -2v-8a2 2 0 0 1 2 -2zM9.4 12a2.6 2.6 0 1 0 5.2 0a2.6 2.6 0 1 0 -5.2 0zM6 9.5v5M18 9.5v5")
    val paste = icon("M8 5h8a2 2 0 0 1 2 2v12a2 2 0 0 1 -2 2h-8a2 2 0 0 1 -2 -2v-12a2 2 0 0 1 2 -2zM9 5a3 3 0 0 1 6 0M9.5 12h5M9.5 16h3")
    val lock = icon("M7 11h10a2 2 0 0 1 2 2v6a2 2 0 0 1 -2 2h-10a2 2 0 0 1 -2 -2v-6a2 2 0 0 1 2 -2zM8 11V7a4 4 0 0 1 8 0v4")
    val eye = icon("M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12zM9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0z")
    val drop = icon("M12 3s6.5 6.6 6.5 11.2a6.5 6.5 0 0 1-13 0C5.5 9.6 12 3 12 3z")
    val shield = icon("M12 3l8 3v6c0 4.5-3.2 7.8-8 9-4.8-1.2-8-4.5-8-9V6z")
    val out = icon("M15 4h4a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1h-4M10 8l-4 4 4 4M6 12h9", true)
    val info = icon("M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0zM12 11v5M12 8v.01")
    val save = icon("M12 4v11M7.5 11l4.5 4.5 4.5-4.5M5 20h14")
    val base = icon("M4 6c0-1.7 3.6-3 8-3s8 1.3 8 3-3.6 3-8 3-8-1.3-8-3zM4 6v12c0 1.7 3.6 3 8 3s8-1.3 8-3V6M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3")
    val page = icon("M6 2h9l4 4v16H6zM14 2v5h5M9 12h7M9 16h7")
    val send = icon("M21 3L10 14M21 3l-7 18-4-7-7-4z")
    val phone = icon("M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1 -2 2h-8a2 2 0 0 1 -2 -2v-16a2 2 0 0 1 2 -2zM11 18h2")
    val more = icon("M3.5 12a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0zM10.5 12a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0zM17.5 12a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0z")
    val settle = icon("M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0zM8 12l2.5 2.5L16 9")
    val archive = icon("M3 4h18v4H3zM5 8v12h14V8M12 17v-5m-3 3 3-3 3 3")
    val restore = icon("M3 4h18v4H3zM5 8v12h14V8M12 12v5m-3-3 3 3 3-3")
    val undo = icon("M9 14L4 9l5-5M4 9h10a6 6 0 0 1 0 12h-3")
    val trash = icon("M3 6h18M8 6V4h8v2m3 0-1 14H6L5 6m4 4v6m6-6v6")

    /** A category by its name; one the person made gets the dots. */
    fun category(name: String): ImageVector = categories[name] ?: more

    /** Is it one of the app's own categories, or one the person made? */
    fun knows(category: String) = category in categories

    private val categories = mapOf(
        "Housing & Rent" to icon("M3 11l9-8 9 8M5 9.5V21h14V9.5M10 21v-6h4v6"),
        "Utility Bills" to icon("M13 2L4 14h7l-1 8 9-12h-7l1-8z"),
        "Phone & Internet" to icon("M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1 -2 2h-8a2 2 0 0 1 -2 -2v-16a2 2 0 0 1 2 -2zM11 18h2"),
        "Groceries" to icon("M7.5 20a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0zM16.5 20a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0zM2 3h3l2.6 12.4a1 1 0 0 0 1 .8h9.2a1 1 0 0 0 1-.8L21 7H6"),
        "Household" to icon("M14.7 6.3a4 4 0 0 0-5.4 5.2L3 17.8 6.2 21l6.3-6.3a4 4 0 0 0 5.2-5.4L15 12l-3-3 2.7-2.7z"),
        "Transport & Fuel" to icon("M4 16v-4l2-6h12l2 6v4M4 12h16v5H4zM5.7 17.5a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0zM14.7 17.5a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0z"),
        "Health" to icon("M9 3h6v6h6v6h-6v6H9v-6H3V9h6z"),
        "Education" to icon("M2 9l10-5 10 5-10 5L2 9zM6 11.5V16c0 1.5 2.7 3 6 3s6-1.5 6-3v-4.5"),
        "Family & Kids" to icon("M4.8 7a3.2 3.2 0 1 0 6.4 0a3.2 3.2 0 1 0 -6.4 0zM2 20v-1.5A4.5 4.5 0 0 1 6.5 14h3A4.5 4.5 0 0 1 14 18.5V20M15.2 11a2.3 2.3 0 1 0 4.6 0a2.3 2.3 0 1 0 -4.6 0zM16 20v-1a3 3 0 0 1 1.5-2.6A3 3 0 0 1 22 19v1"),
        "Personal Care" to icon("M3 6a3 3 0 1 0 6 0a3 3 0 1 0 -6 0zM3 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0zM20 4L8.1 15.9M14.5 14.5L20 20M8.1 8.1L12 12"),
        "Clothing" to icon("M8 3L2 7l2.5 4L7 9.5V21h10V9.5l2.5 1.5L22 7l-6-4a4 4 0 0 1-8 0z"),
        "Eating Out & Fun" to icon("M7 2v8M4 2v5a3 3 0 0 0 6 0V2M7 10v12M17 22V2c-2.5 1-4 4-4 7.5 0 2.5 1.5 4 4 4"),
        "Subscriptions" to icon("M21 12a9 9 0 0 1-15.5 6.2L3 16M3 21v-5h5M3 12a9 9 0 0 1 15.5-6.2L21 8M21 3v5h-5"),
        "Gifts & Occasions" to icon("M3 8h18v4h-18zM5 12v9h14v-9M12 8v13M12 8C8 8 6.5 6.5 7 4.8S10.5 3 12 8zM12 8c4 0 5.5-1.5 5-3.2S13.5 3 12 8z"),
        "Fees & Obligations" to icon("M6 2h9l4 4v16H6zM14 2v5h5M9 12h7M9 16h7"),
        "Savings" to icon("M4 11a7 6 0 0 1 7-5h4l3-2v3.5A6 6 0 0 1 20 10h2v4h-2.5A7 7 0 0 1 17 16.5V20h-3v-2h-4v2H7v-3.5A6 6 0 0 1 4 11zM15.5 10.5h.01"),
        "Other" to more,
    )

    /** Its name is its drawing, so that a file on paper can have the same picture. [turns]: it points to a side, so it points to the other one where the page runs from right to left. */
    private fun icon(path: String, turns: Boolean = false): ImageVector = ImageVector.Builder(path, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f, autoMirror = turns)
        .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()
}
