package social.hop.ui.onboarding

import social.hop.platform.DeviceWords
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * What everyone agrees to before entering Hop. Shown before an account is created or
 * restored, and once more to existing users whenever [VERSION] goes up.
 *
 * Changing any text a person agrees to means raising [VERSION], so everyone sees it again.
 */
object Consent {
    /** Raise this when the points change in substance. */
    const val VERSION = 1

    const val PRIVACY_URL = "https://hop.nareshkarthigeyan.com/privacy"
    const val TERMS_URL = "https://hop.nareshkarthigeyan.com/terms"

    data class Point(val tag: String, val title: String, val body: String)

    val POINTS: List<Point> = listOf(
        Point(
            "consent-responsible",
            "You're responsible for what you post",
            "Everything you post, send or share comes from you and is signed with your key. No company moderates it or vouches for it.",
        ),
        Point(
            "consent-decent",
            "Use it decently",
            "Don't use Hop to harass or threaten anyone, to pretend to be someone else, to share other people's private information or illegal content, or to harm anyone. If you break the law, that's on you.",
        ),
        Point(
            "consent-deleting",
            "Deleting isn't guaranteed",
            "Deleting a post or message asks your friends' phones and pubs to remove it. Copies can stay on phones and pubs that already have it, and anyone can take a screenshot. Assume you can't fully take back anything you post.",
        ),
        Point(
            "consent-words",
            "Losing your backup words means losing your account",
            "If you lose ${DeviceWords.thisDevice} and your 24 backup words, nobody can recover your account, and nobody can delete it either. Your posts stay on friends' phones and pubs. If you want it gone, use Delete account in Settings while you still can.",
        ),
        Point(
            "consent-warranty",
            "No warranty",
            "Hop is free software under the GPL, provided as is, with no warranty.",
        ),
    )

    /** Whether someone who accepted [accepted] (0: never) must see the screen. */
    fun needed(accepted: Int): Boolean = accepted < VERSION

    /** Existing users (onboarded before agreeing to this version) see it once, full screen, on launch. */
    fun interstitial(settings: social.hop.data.AppSettings): Boolean = settings.onboardingDone && needed(settings.consentVersion)

    /** The agree button is enabled only when every point is ticked. */
    fun canAgree(ticked: Set<String>): Boolean = POINTS.all { it.tag in ticked }
}

/**
 * The consent screen: one tick per point, and "I understand and agree" stays disabled
 * until all five are ticked. [onBack] is null where there's nowhere to go back to
 * (the interstitial for existing users).
 */
@Composable
fun ConsentScreen(
    onAgree: () -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    update: Boolean = false,
    /** Screenshot tests only. */
    initiallyTicked: Set<String> = emptySet(),
) {
    var ticked by rememberSaveable { mutableStateOf(initiallyTicked) }
    val c = HopTheme.colors
    Column(modifier.fillMaxSize().background(c.background).testTag("consent")) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.xl),
        ) {
            Spacer(Modifier.height(Space.l))
            Text(
                if (update) "We've updated what you agree to" else "Before you start",
                style = HopTheme.type.display,
                color = c.text,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(Space.s))
            Text(
                "Hop has no company in the middle, so a few things work differently. Please read each one and tick it.",
                style = HopTheme.type.bodyLarge,
                color = c.secondary,
            )
            Spacer(Modifier.height(Space.l))
            Consent.POINTS.forEach { p ->
                ConsentPoint(p, checked = p.tag in ticked, onChange = { on -> ticked = if (on) ticked + p.tag else ticked - p.tag })
                Spacer(Modifier.height(Space.s))
            }
            ConsentLinks()
            Spacer(Modifier.height(Space.l))
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.xl, vertical = Space.l)) {
            PillButton(
                "I understand and agree",
                onAgree,
                style = ButtonStyle.Ink,
                enabled = Consent.canAgree(ticked),
                modifier = Modifier.fillMaxWidth().testTag("consent-agree"),
            )
            if (onBack != null) {
                Spacer(Modifier.height(Space.s))
                PillButton("Back", onBack, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth().testTag("consent-back"))
            }
        }
    }
}

/** The same text, read only: Settings → About → What you agreed to. */
@Composable
fun ConsentText(acceptedAt: Long?, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Column(modifier.fillMaxWidth().padding(horizontal = Space.xl)) {
        Text(
            "Hop has no company in the middle, so a few things work differently. You agreed to these before you started.",
            style = HopTheme.type.bodyLarge,
            color = c.secondary,
        )
        Spacer(Modifier.height(Space.l))
        Consent.POINTS.forEach { p ->
            Text(p.title, style = HopTheme.type.title, color = c.text)
            Spacer(Modifier.height(Space.xs))
            Text(p.body, style = HopTheme.type.body, color = c.secondary)
            Spacer(Modifier.height(Space.l))
        }
        if (acceptedAt != null && acceptedAt > 0) {
            val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(java.util.Date(acceptedAt))
            Text("Agreed on $date (version ${Consent.VERSION}).", style = HopTheme.type.caption, color = c.tertiary)
            Spacer(Modifier.height(Space.m))
        }
        ConsentLinks()
        Spacer(Modifier.height(Space.xl))
    }
}

@Composable
private fun ConsentPoint(p: Consent.Point, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (checked) c.text.copy(alpha = 0.5f) else c.hairline, RoundedCornerShape(16.dp))
            .toggleable(checked, role = Role.Checkbox, onValueChange = onChange)
            .padding(Space.m)
            .testTag(p.tag),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 2.dp)
                .size(22.dp)
                .background(if (checked) c.text else c.background, RoundedCornerShape(6.dp))
                .border(1.5.dp, if (checked) c.text else c.tertiary, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Icon(HopIcons.Check, null, Modifier.size(15.dp), tint = c.background)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(p.title, style = HopTheme.type.title, color = c.text)
            Spacer(Modifier.height(Space.xs))
            Text(p.body, style = HopTheme.type.callout, color = c.secondary)
        }
    }
}

@Composable
private fun ConsentLinks() {
    val context = LocalPlatformContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        PillButton("Privacy Policy", { social.hop.ui.settings.openLink(context, Consent.PRIVACY_URL) }, small = true, style = ButtonStyle.Outline, modifier = Modifier.weight(1f).testTag("consent-privacy"))
        PillButton("Terms", { social.hop.ui.settings.openLink(context, Consent.TERMS_URL) }, small = true, style = ButtonStyle.Outline, modifier = Modifier.weight(1f).testTag("consent-terms"))
    }
}

/** Settings → About → What you agreed to. */
@Composable
fun ConsentSettingsScreen(onBack: () -> Unit) {
    val container = social.hop.ui.common.LocalAppContainer.current
    val settings by container.prefs.settings.collectAsStateWithLifecycle(initialValue = null)
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background)) {
        social.hop.ui.components.HopTopBar("What you agreed to", onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Spacer(Modifier.height(Space.m))
            ConsentText(settings?.consentAt)
        }
    }
}
