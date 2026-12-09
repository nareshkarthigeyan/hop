package social.hop.ui.settings

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import social.hop.media.ImageCodec
import social.hop.ui.common.rememberImagePickers
import social.hop.ui.components.HopIcons
import social.hop.util.Format
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.Limits
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

data class EditProfileState(
    val me: Profile? = null,
    val name: String = "",
    val bio: String = "",
    val saving: Boolean = false,
    val saved: Boolean = false,
    /** A picked photo waiting to be cropped. */
    val cropping: Bitmap? = null,
    val encoding: Boolean = false,
)

class EditProfileViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(EditProfileState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching { container.backend.me() }.onSuccess { me ->
                _state.update { it.copy(me = me, name = me.displayName.orEmpty(), bio = me.bio.orEmpty()) }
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
                    ImageCodec.avatar(source, RectF(rect[0], rect[1], rect[2], rect[3]))
                }
                container.backend.setAvatar(encoded.bytes)
                container.backend.me()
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
            runCatching { container.backend.setAvatar(null); container.backend.me() }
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
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            runCatching { container.backend.setProfile(s.name.trim().ifEmpty { null }, s.bio.trim().ifEmpty { null }) }
                .onSuccess {
                    if (announce) container.toast("Profile updated. Friends see it as they sync.")
                    _state.update { it.copy(saving = false, saved = true) }
                }
                .onFailure { e -> _state.update { it.copy(saving = false) }; container.toast(e.friendly()) }
        }
    }
}

@Composable
fun EditProfileScreen() {
    val vm = hopViewModel { EditProfileViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    LaunchedEffect(state.saved) { if (state.saved) nav.back() }
    val pickers = rememberImagePickers(maxEdge = 1024, onImages = { it.firstOrNull()?.let(vm::cropPhoto) }, onError = vm::toast)
    state.cropping?.let { bmp ->
        BackHandler(onBack = vm::cancelCrop)
        AvatarCrop(bmp, working = state.encoding, onCancel = vm::cancelCrop, onUse = vm::usePhoto)
        return
    }

    Column(Modifier.fillMaxSize().background(c.background).imePadding()) {
        HopTopBar("Edit profile", onBack = nav::back, actions = {
            PillButton("Save", { vm.save() }, small = true, style = ButtonStyle.Ink, enabled = !state.saving && state.me != null, modifier = Modifier.padding(end = 8.dp).testTag("save-profile"))
        })
        val me = state.me ?: return@Column
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().padding(vertical = Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(me, 96.dp, modifier = Modifier.testTag("edit-avatar"))
                Spacer(Modifier.height(Space.m))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PillButton("Choose photo", { pickers.pick(1) }, small = true, style = ButtonStyle.Outline, leading = HopIcons.Photo, modifier = Modifier.testTag("choose-photo"))
                    PillButton("Take photo", pickers.takePhoto, small = true, style = ButtonStyle.Outline, leading = HopIcons.Camera, modifier = Modifier.testTag("take-photo"))
                }
                Spacer(Modifier.height(Space.m))
                val photo = me.avatarImage
                Text(
                    if (photo != null) "Photo, ${Format.bytes(photo.size.toLong())}. It travels with your profile, so it's kept tiny."
                    else "Without a photo, your avatar is drawn from your key: the same on every phone, and it can't be faked.",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                    modifier = Modifier.padding(horizontal = Space.xxl).testTag("avatar-caption"),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                if (photo != null) {
                    Text(
                        "Remove photo",
                        style = HopTheme.type.label,
                        color = c.secondary,
                        modifier = Modifier.padding(top = Space.s).clickable(onClick = vm::removePhoto).padding(8.dp).testTag("remove-photo"),
                    )
                }
            }
            Hairline()
            Field("Name", state.name, vm::onName, placeholder = me.generatedName, limit = Limits.DISPLAY_NAME_MAX, tag = "name-field")
            Hairline(Modifier.padding(start = Space.page))
            Field("Bio", state.bio, vm::onBio, placeholder = "A line about you", limit = Limits.BIO_MAX, multiline = true, tag = "bio-field")
            Hairline(Modifier.padding(start = Space.page))
            Row(Modifier.padding(Space.page)) {
                Text("Handle", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.weight(0.3f))
                Column(Modifier.weight(0.7f)) {
                    Text("@${me.handle}", style = HopTheme.type.callout, color = c.text)
                    Text("Handles come from your key and never change.", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(top = 2.dp))
                }
            }
            Hairline()
        }
    }
}

@Composable
private fun Field(label: String, value: String, onValue: (String) -> Unit, placeholder: String, limit: Int, tag: String, multiline: Boolean = false) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(Space.page)) {
        Text(label, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.weight(0.3f).padding(top = 1.dp))
        Column(Modifier.weight(0.7f)) {
            androidx.compose.foundation.layout.Box {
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
