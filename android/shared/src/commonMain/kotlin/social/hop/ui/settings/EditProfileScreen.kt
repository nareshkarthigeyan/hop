package social.hop.ui.settings

import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import social.hop.ui.common.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.PhotoGridStyle
import social.hop.data.model.HopEvent
import social.hop.data.model.Limits
import social.hop.data.model.PhotoAlbum
import social.hop.data.model.Profile
import social.hop.media.ImageCodec
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberImagePickers
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.profile.ProfileLayout
import social.hop.ui.profile.ProfileRoutes
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format

data class EditProfileState(
    val me: Profile? = null,
    val name: String = "",
    val bio: String = "",
    val saving: Boolean = false,
    val saved: Boolean = false,
    /** A picked photo waiting to be cropped. */
    val cropping: Bitmap? = null,
    val encoding: Boolean = false,
    /** What others see: tab order and hidden tabs (the grid style is [AppContainer.photoGrid]). */
    val layout: ProfileLayout = ProfileLayout(),
    val albums: List<PhotoAlbum> = emptyList(),
    /** profile: my links (#106). */
    val links: List<social.hop.data.ProfileLink> = emptyList(),
    /** profile: my profile is private (#76). */
    val private: Boolean = false,
) {
    /** Name or bio differ from what is published. */
    val dirty: Boolean
        get() = me != null && (name.trim() != me.displayName.orEmpty() || bio.trim() != me.bio.orEmpty())
}

/**
 * Edit profile: every profile setting in one place (name, photo, bio, links, birthday, privacy, layout, albums,
 * archive and sharing). Name and bio wait for Save; everything else applies at once, like Settings.
 */
class EditProfileViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(EditProfileState())
    val state = _state.asStateFlow()
    private val backend get() = container.backend
    val grid = container.photoGrid

    /** The layout code I last published (null: none yet, or not read yet). */
    private var published: Int? = null

    init {
        viewModelScope.launch {
            runCatching { backend.me() }.onSuccess { me ->
                _state.update { it.copy(me = me, name = me.displayName.orEmpty(), bio = me.bio.orEmpty()) }
                refreshExtras(me)
            }
        }
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.ProfilesChanged || it is HopEvent.TimelineChanged }.collect {
                val me = runCatching { backend.me() }.getOrNull() ?: return@collect
                // Keep what is being typed; only the published profile changes under it.
                _state.update { it.copy(me = me) }
                refreshExtras(me)
            }
        }
    }

    private suspend fun refreshExtras(me: Profile) {
        runCatching { backend.profileGrid(me.feed) }.onSuccess { code ->
            published = code
            _state.update { it.copy(layout = ProfileLayout.fromCode(code)) }
        }
        runCatching { backend.photoAlbums(me.feed) }.onSuccess { list -> _state.update { it.copy(albums = list) } }
        runCatching { backend.profileLinks(me.feed) }.onSuccess { list -> _state.update { it.copy(links = list) } }
        runCatching { backend.profilePrivate(me.feed) }.onSuccess { on -> _state.update { it.copy(private = on) } }
    }

    /** profile: private or public (#76). Shows at once; put back if it can't be published. */
    fun setPrivate(on: Boolean) {
        val before = _state.value.private
        if (before == on) return
        _state.update { it.copy(private = on) }
        viewModelScope.launch {
            runCatching { backend.setProfilePrivate(on) }
                .onSuccess {
                    container.toast(if (on) "Your profile is private. New media is for friends." else "Your profile is public")
                }
                .onFailure { e ->
                    _state.update { it.copy(private = before) }
                    container.toast(e.friendly())
                }
        }
    }

    fun cropPhoto(bitmap: Bitmap) = _state.update { it.copy(cropping = bitmap) }
    fun cancelCrop() = _state.update { it.copy(cropping = null) }

    fun usePhoto(rect: FloatArray) {
        val source = _state.value.cropping ?: return
        _state.update { it.copy(encoding = true) }
        viewModelScope.launch {
            runCatching {
                val encoded = withContext(Dispatchers.Default) {
                    ImageCodec.avatar(source, androidx.compose.ui.geometry.Rect(rect[0], rect[1], rect[2], rect[3]))
                }
                backend.setAvatar(encoded.bytes)
                backend.me()
            }.onSuccess { me ->
                _state.update { it.copy(me = me, cropping = null, encoding = false) }
                container.toast("Photo updated. Friends see it as they sync.")
            }.onFailure { e ->
                _state.update { it.copy(encoding = false) }
                container.toast(e.friendly())
            }
        }
    }

    fun removePhoto() {
        viewModelScope.launch {
            runCatching { backend.setAvatar(null); backend.me() }
                .onSuccess { me -> _state.update { it.copy(me = me) }; container.toast("Photo removed") }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun toast(msg: String) = container.toast(msg)

    fun onName(v: String) = _state.update { it.copy(name = v.take(Limits.DISPLAY_NAME_MAX)) }
    fun onBio(v: String) = _state.update { it.copy(bio = v.take(Limits.BIO_MAX)) }

    /** [announce] off (onboarding): no "Profile updated" toast, the next step says enough. */
    fun save(announce: Boolean = true) {
        val s = _state.value
        if (!s.dirty) {
            // Nothing typed: Save just closes (everything else here applies at once).
            _state.update { it.copy(saved = true) }
            return
        }
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            runCatching { backend.setProfile(s.name.trim().ifEmpty { null }, s.bio.trim().ifEmpty { null }) }
                .onSuccess {
                    if (announce) container.toast("Profile updated. Friends see it as they sync.")
                    _state.update { it.copy(saving = false, saved = true) }
                }
                .onFailure { e -> _state.update { it.copy(saving = false) }; container.toast(e.friendly()) }
        }
    }

    /** My grid layout: kept on this phone and published, so others see my grid this way too. */
    fun setGridStyle(style: PhotoGridStyle) {
        viewModelScope.launch {
            container.prefs.setPhotoGrid(style)
            // The flags (tab order, hidden tabs) share the code: keep them.
            val next = ProfileLayout.withGrid(published, style)
            runCatching { backend.setProfileGrid(next) }
                .onSuccess { published = next }
                .onFailure { container.toast("Saved here. Others will see the new layout once Hop is running.") }
        }
    }

    /** Media before Posts, for me and everyone who opens my profile. */
    fun setMediaFirst(on: Boolean) = setLayoutFlag(ProfileLayout.MEDIA_FIRST, on) { it.copy(mediaFirst = on) }

    /** Hides the Likes and Replies tabs from others (I still see them). */
    fun setHideActivity(on: Boolean) = setLayoutFlag(ProfileLayout.HIDE_ACTIVITY, on) { it.copy(hideActivity = on) }

    private fun setLayoutFlag(flag: Int, on: Boolean, change: (ProfileLayout) -> ProfileLayout) {
        val before = _state.value.layout
        _state.update { it.copy(layout = change(before)) }
        viewModelScope.launch {
            val next = ProfileLayout.withFlag(published, container.photoGrid.value, flag, on)
            runCatching { backend.setProfileGrid(next) }
                .onSuccess { published = next }
                .onFailure { e ->
                    _state.update { it.copy(layout = before) }
                    container.toast(e.friendly())
                }
        }
    }
}

@Composable
fun EditProfileScreen() {
    val vm = hopViewModel { EditProfileViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val grid by vm.grid.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    LaunchedEffect(state.saved) { if (state.saved) nav.back() }
    val pickers = rememberImagePickers(maxEdge = 1024, onImages = { it.firstOrNull()?.let(vm::cropPhoto) }, onError = vm::toast)
    var discardAsk by remember { mutableStateOf(false) }
    var gridSheet by remember { mutableStateOf(false) }
    var birthdaySheet by remember { mutableStateOf(false) }
    var publicAsk by remember { mutableStateOf(false) }
    if (birthdaySheet) social.hop.ui.profile.BirthdaySheet(onDismiss = { birthdaySheet = false })
    state.cropping?.let { bmp ->
        BackHandler(onBack = vm::cancelCrop)
        AvatarCrop(bmp, working = state.encoding, onCancel = vm::cancelCrop, onUse = vm::usePhoto)
        return
    }
    // Typed but unsaved: ask before throwing it away.
    BackHandler(enabled = state.dirty && !state.saving) { discardAsk = true }
    val back = { if (state.dirty && !state.saving) discardAsk = true else nav.back() }

    Column(Modifier.fillMaxSize().background(c.background).imePadding().testTag("edit-profile-screen")) {
        HopTopBar("Edit profile", onBack = back, actions = {
            PillButton(
                "Save", { vm.save() }, small = true, style = ButtonStyle.Ink,
                enabled = !state.saving && state.me != null,
                modifier = Modifier.padding(end = 8.dp).testTag("save-profile"),
            )
        })
        val me = state.me ?: return@Column
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            PhotoBlock(me, onChoose = { pickers.pick(1) }, onTake = pickers.takePhoto, onRemove = vm::removePhoto)
            Hairline()
            Field("Name", state.name, vm::onName, placeholder = me.generatedName, limit = Limits.DISPLAY_NAME_MAX, tag = "name-field")
            Hairline(Modifier.padding(start = Space.page))
            Row(Modifier.padding(Space.page)) {
                Text("Handle", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.weight(0.3f))
                Column(Modifier.weight(0.7f)) {
                    Text("@${me.handle}", style = HopTheme.meta(HopTheme.type.callout), color = c.text)
                    Text("Handles come from your key and never change.", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(top = 2.dp))
                }
            }
            Hairline(Modifier.padding(start = Space.page))
            Field("Bio", state.bio, vm::onBio, placeholder = "A line about you", limit = Limits.BIO_MAX, multiline = true, tag = "bio-field")
            Hairline(Modifier.padding(start = Space.page))
            SettingsNavRow("Links", social.hop.ui.profile.linksLine(state.links), tag = "profile-links-row") {
                nav.go(ProfileRoutes.LINKS)
            }

            SettingsHeader("Birthday")
            val birthday by social.hop.ui.common.LocalAppContainer.current.birthdays.mine.collectAsStateWithLifecycle()
            SettingsNavRow(
                if (birthday == null) "Add your birthday" else "Birthday",
                social.hop.ui.profile.birthdayLine(birthday),
                tag = "profile-birthday-row",
            ) { birthdaySheet = true }

            SettingsHeader("Privacy")
            SettingsSwitchRow(
                social.hop.ui.profile.PrivateProfile.TITLE,
                social.hop.ui.profile.PrivateProfile.SWITCH_BODY,
                checked = state.private,
                tag = "profile-private",
            ) { on -> if (on) vm.setPrivate(true) else publicAsk = true }
            SettingsSwitchRow(
                "Hide likes and replies",
                "Others don't see those tabs on your profile. You still do.",
                checked = state.layout.hideActivity,
                tag = "profile-hide-activity",
            ) { vm.setHideActivity(it) }

            SettingsHeader("Profile layout")
            SettingsSwitchRow(
                "Show media first",
                "Your profile opens on Media instead of Posts, for you and everyone who visits.",
                checked = state.layout.mediaFirst,
                tag = "profile-media-first",
            ) { vm.setMediaFirst(it) }
            SettingsNavRow("Media grid", "How everyone sees your media", tag = "grid-style", value = grid.title) { gridSheet = true }
            SettingsNavRow("Albums", albumsLine(state.albums), tag = "profile-albums") { nav.go(ProfileRoutes.ALBUMS) }

            SettingsHeader("Archive")
            SettingsNavRow("Archived media", "Hidden from your profile. Put it back any time.", tag = "profile-archive") { nav.go(ProfileRoutes.ARCHIVE) }

            SettingsHeader("Share")
            // profile (#105): my profile link.
            val ctx = social.hop.platform.LocalPlatformContext.current
            SettingsNavRow("Your profile link", social.hop.data.HandleLinks.link(me.handle, me.feed).removePrefix("https://").substringBefore('#'), tag = "profile-link-row") {
                social.hop.ui.common.copyText(ctx, social.hop.data.HandleLinks.link(me.handle, me.feed))
                vm.toast("Link copied. Anyone with Hop can open your profile from it.")
            }
            SettingsNavRow("Invite a friend", "A link or QR code. Whoever opens it becomes your friend.", tag = "profile-invite-row") { nav.go(Routes.INVITE) }
            SettingsFootnote(
                "Others see changes once your profile reaches their phone. Older versions of Hop show your name, photo and bio, and skip the rest, private media included.",
                Modifier.padding(top = Space.s),
            )
            Spacer(Modifier.height(Space.xxl))
        }
    }

    if (gridSheet) {
        GridStyleSheet(grid, onDismiss = { gridSheet = false }) { s -> gridSheet = false; vm.setGridStyle(s) }
    }
    if (publicAsk) {
        AlertDialog(
            // Dialogs are their own window: keep test tags visible to UI automation.
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            onDismissRequest = { publicAsk = false },
            containerColor = c.surface,
            title = { Text(social.hop.ui.profile.PrivateProfile.PUBLIC_TITLE, style = HopTheme.type.title, color = c.text) },
            text = { Text(social.hop.ui.profile.PrivateProfile.PUBLIC_BODY, style = HopTheme.type.callout, color = c.secondary) },
            confirmButton = {
                TextButton(onClick = { publicAsk = false; vm.setPrivate(false) }, modifier = Modifier.testTag("make-public")) {
                    Text("Make public", color = c.text, style = HopTheme.type.label)
                }
            },
            dismissButton = {
                TextButton(onClick = { publicAsk = false }, modifier = Modifier.testTag("keep-private")) {
                    Text("Keep private", color = c.secondary, style = HopTheme.type.label)
                }
            },
        )
    }
    if (discardAsk) {
        AlertDialog(
            // Dialogs are their own window: keep test tags visible to UI automation.
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            onDismissRequest = { discardAsk = false },
            containerColor = c.surface,
            title = { Text("Discard your changes?", style = HopTheme.type.title, color = c.text) },
            text = { Text("Your new name or bio hasn't been saved.", style = HopTheme.type.callout, color = c.secondary) },
            confirmButton = {
                TextButton(onClick = { discardAsk = false; nav.back() }, modifier = Modifier.testTag("discard-edit")) {
                    Text("Discard", color = c.danger, style = HopTheme.type.label)
                }
            },
            dismissButton = { TextButton(onClick = { discardAsk = false }) { Text("Keep editing", color = c.text, style = HopTheme.type.label) } },
        )
    }
}

/** "3 albums", or what albums are for when there are none. */
internal fun albumsLine(albums: List<PhotoAlbum>): String = when (albums.size) {
    0 -> "Group your media into pages on your profile"
    1 -> "1 album"
    else -> "${albums.size} albums"
}

@Composable
private fun PhotoBlock(me: Profile, onChoose: () -> Unit, onTake: () -> Unit, onRemove: () -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().padding(vertical = Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
        Avatar(me, 96.dp, modifier = Modifier.testTag("edit-avatar"))
        Spacer(Modifier.height(Space.m))
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PillButton("Choose photo", onChoose, small = true, style = ButtonStyle.Outline, leading = HopIcons.Photo, modifier = Modifier.weight(1f).testTag("choose-photo"))
            PillButton("Take photo", onTake, small = true, style = ButtonStyle.Outline, leading = HopIcons.Camera, modifier = Modifier.weight(1f).testTag("take-photo"))
        }
        Spacer(Modifier.height(Space.m))
        val photo = me.avatarImage
        Text(
            if (photo != null) "Photo, ${Format.bytes(photo.size.toLong())}. It travels with your profile, so it's kept tiny."
            else "Without a photo, your avatar is drawn from your key: the same on every phone, and it can't be faked.",
            style = HopTheme.type.caption,
            color = c.secondary,
            modifier = Modifier.padding(horizontal = Space.xxl).testTag("avatar-caption"),
            textAlign = TextAlign.Center,
        )
        if (photo != null) {
            Text(
                "Remove photo",
                style = HopTheme.type.label,
                color = c.secondary,
                modifier = Modifier.padding(top = Space.s).clickable(onClick = onRemove).padding(8.dp).testTag("remove-photo"),
            )
        }
    }
}

/** The four media grid layouts, each with a small picture of its tiles. */
@Composable
private fun GridStyleSheet(current: PhotoGridStyle, onDismiss: () -> Unit, onPick: (PhotoGridStyle) -> Unit) {
    val c = HopTheme.colors
    HopSheet(onDismiss, tag = "grid-style-sheet") {
        Text("Media grid", style = HopTheme.type.title, color = c.text)
        Text("Everyone who opens your profile sees your media this way.", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = Space.xs))
        Spacer(Modifier.height(Space.m))
        PhotoGridStyle.entries.forEachIndexed { i, s ->
            if (i > 0) Hairline()
            val selected = s == current
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.RadioButton) { onPick(s) }
                    .semantics { this.selected = selected }
                    .padding(vertical = 12.dp)
                    .testTag("grid-${s.name.lowercase()}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GridGlyph(s)
                Spacer(Modifier.width(Space.l))
                Column(Modifier.weight(1f)) {
                    Text(s.title, style = HopTheme.type.headline, color = c.text)
                    Text(gridBlurb(s), style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = Space.xxs))
                }
                Box(Modifier.size(20.dp).border(if (selected) 6.dp else 1.5.dp, if (selected) c.accent else c.tertiary, CircleShape))
            }
        }
    }
}

private fun gridBlurb(s: PhotoGridStyle): String = when (s) {
    PhotoGridStyle.Portrait -> "Tall tiles, three across"
    PhotoGridStyle.Square -> "Square tiles, three across"
    PhotoGridStyle.Large -> "Two bigger tiles across"
    PhotoGridStyle.Original -> "Each photo's own shape, nothing cropped"
}

/** A tiny drawing of two rows of a layout's tiles. */
@Composable
private fun GridGlyph(s: PhotoGridStyle) {
    val c = HopTheme.colors
    val tile = RoundedCornerShape(2.dp)
    Column(Modifier.width(40.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(2) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                val widths: List<Float> = when (s) {
                    PhotoGridStyle.Original -> if (row == 0) listOf(1.4f, 0.8f, 0.8f) else listOf(0.8f, 1.4f, 0.8f)
                    else -> List(s.columns) { 1f }
                }
                val h = when (s) {
                    PhotoGridStyle.Portrait -> 16.dp
                    PhotoGridStyle.Square -> 12.dp
                    PhotoGridStyle.Large -> 20.dp
                    PhotoGridStyle.Original -> 12.dp
                }
                widths.forEach { w -> Box(Modifier.weight(w).height(h).background(c.raised, tile).border(1.dp, c.hairline, tile)) }
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, onValue: (String) -> Unit, placeholder: String, limit: Int, tag: String, multiline: Boolean = false) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(Space.page)) {
        Text(label, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.weight(0.3f).padding(top = 1.dp))
        Column(Modifier.weight(0.7f)) {
            Box {
                if (value.isEmpty()) Text(placeholder, style = HopTheme.type.callout, color = c.tertiary)
                BasicTextField(
                    value, onValue,
                    singleLine = !multiline,
                    textStyle = HopTheme.type.callout.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().heightIn(min = if (multiline) 60.dp else 0.dp).testTag(tag),
                )
            }
            if (value.length > limit * 0.8) {
                Text("${limit - value.length}", style = HopTheme.type.numeric, color = c.secondary, modifier = Modifier.align(Alignment.End).padding(top = 4.dp))
            }
        }
    }
}
