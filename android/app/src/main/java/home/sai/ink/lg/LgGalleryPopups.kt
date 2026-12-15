package home.sai.ink.lg

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Phase 2B gallery: Popover, Dropdown Menu (stretch, and `over`), Menu (grow, checkbox/radio/shortcuts/submenu), Select, Dialog
 * (form, alert, three answers stacked, confirm from code) and the Toaster. The overlay host is the root's (LiquidGlassRoot).
 */
@Composable
fun LgGalleryPopupsSection() {
    val scope = rememberCoroutineScope()
    GalleryLabel("Popover (morph): the button becomes the surface; from Bottom, then from Top over its edge")
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        LgPopover("Remind me") {
            LgPopoverTitle("Remind me")
            LgPopoverDescription("Pick when this should come back.")
            LgPopoverClose({ LgToast.success("Reminder set", "In an hour") }) { Text("In an hour") }
            LgPopoverClose({ LgToast.success("Reminder set", "Tomorrow morning") }, solid = true) { Text("Tomorrow morning") }
        }
        LgPopover("Edge, from top", from = LgPopupFrom.Top, over = LgOver.Edge) {
            LgPopoverTitle("From the edge")
            LgPopoverDescription("It grows away from the button's own edge.")
            LgPopoverClose { Text("Close") }
        }
    }
    GalleryLabel("Dropdown Menu: stretches out on a neck (items one after another); with over: the control unfolds")
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        LgDropdownMenu(label = { Text("Options") }) {
            LgDropdownMenuItem({ LgToast("Renamed") }) { Text("Rename") }
            LgDropdownMenuItem({ LgToast("Duplicated") }) { Text("Duplicate") }
            LgDropdownMenuSeparator()
            LgDropdownMenuItem({ LgToast.error("Deleted") }, destructive = true) { Text("Delete") }
        }
        LgDropdownMenu(label = { LgPopupText("Over centre") }, over = LgOver.Center) {
            LgDropdownMenuItem({}) { Text("Rename") }
            LgDropdownMenuItem({}) { Text("Duplicate") }
            LgDropdownMenuItem({}, destructive = true) { Text("Delete") }
        }
    }
    GalleryLabel("Menu (grow): the glass pours into the menu; checkbox, radio, group label, shortcut, submenu; icon trigger")
    var pinned by remember { mutableStateOf(true) }
    var sort by remember { mutableStateOf("name") }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        LgMenu(label = { Text("Actions") }) {
            LgMenuItem({ LgToast.info("Saved to library") }) { Text("Save to library"); LgMenuShortcut("⌘S") }
            LgMenuCheckboxItem(pinned, { pinned = it }) { Text("Pinned") }
            LgMenuSeparator()
            LgMenuGroup {
                LgMenuLabel("Sort by")
                LgMenuRadioGroup(sort, { sort = it }) {
                    LgMenuRadioItem("name") { Text("Name") }
                    LgMenuRadioItem("date") { Text("Date") }
                }
            }
            LgMenuSeparator()
            LgMenuSub {
                LgMenuSubTrigger("Move to")
                LgMenuSubContent {
                    LgMenuItem({ LgToast("Archived") }) { Text("Archive") }
                    LgMenuItem({ LgToast("Moved to trash") }) { Text("Trash") }
                }
            }
            LgMenuItem({ LgToast.error("Deleted") }, destructive = true) { Text("Delete") }
        }
        LgMenu(label = { Text("•••") }, modifier = Modifier.width(48.dp), spec = LgMenuIconSpec, align = LgAlign.End) {
            LgMenuItem({ LgToast("Edit") }) { Text("Edit") }
            LgMenuItem({ LgToast("Share") }) { Text("Share") }
        }
    }
    GalleryLabel("Select (stretch, same width as its button)")
    var role by remember { mutableStateOf<String?>(null) }
    LgSelect(
        label = "Delivery", placeholder = "Choose a speed", value = role, onValueChange = { role = it },
        options = listOf(LgSelectOption("standard", "Standard"), LgSelectOption("express", "Express"), LgSelectOption("same", "Same day"), LgSelectOption("pickup", "Pickup (closed today)", disabled = true)),
    )

    GalleryLabel("Dialog: a form (focus lands in the field, Back / the dim / Cancel close it), an alert, three stacked, confirm from code")
    val rename = rememberLgDialogController()
    val alertC = rememberLgDialogController()
    val three = rememberLgDialogController()
    val ask = remember { lgConfirm() }
    var name by remember { mutableStateOf("Spring launch") }
    var draft by remember { mutableStateOf(name) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        LgDialogTrigger(rename, size = LgButtonSize.Lg) { Text(name) }
        GlassButton({ alertC.show() }) { Text("Alert") }
        GlassButton({ three.show() }) { Text("Three") }
        GlassButton({ scope.launch { if (ask()) LgToast.success("Board deleted") else LgToast("Kept it") } }) { Text("Confirm()") }
    }
    LgDialog(rename) {
        LgDialogTitle("Rename Board")
        LgDialogDescription("Everyone on the team will see the new name.")
        BasicTextField(
            draft, { draft = it }, singleLine = true, cursorBrush = SolidColor(Color(0xFF0088FF)),
            textStyle = TextStyle(color = androidx.compose.material3.LocalContentColor.current, fontSize = 15.sp),
            modifier = Modifier.fillMaxWidth().height(48.dp).background(androidx.compose.material3.LocalContentColor.current.copy(alpha = 0.08f), RoundedCornerShape(percent = 50)).padding(horizontal = 20.dp, vertical = 14.dp),
        )
        LgDialogFooter {
            LgDialogClose("Cancel")
            LgDialogClose("Save", variant = LgDialogVariant.Solid, onClick = { if (draft.isNotBlank()) name = draft.trim() })
        }
    }
    LgDialog(alertC, alert = true) {
        LgDialogTitle("Delete this board?")
        LgDialogDescription("It leaves the sidebar. You can bring it back from Settings.")
        LgDialogFooter { LgDialogClose("Cancel"); LgDialogClose("Delete", variant = LgDialogVariant.Solid) }
    }
    LgDialog(three, alert = true) {
        LgDialogTitle("Save changes to Untitled?")
        LgDialogDescription("Your changes will be lost if you do not save them.")
        LgDialogFooter { LgDialogClose("Cancel"); LgDialogClose("Don't Save", variant = LgDialogVariant.Destructive); LgDialogClose("Save", variant = LgDialogVariant.Solid) }
    }
    LgDialog(ask.controller, alert = true) {
        LgDialogTitle("Empty the trash?")
        LgDialogDescription("Everything in it is deleted for good.")
        LgDialogFooter { LgDialogClose("Cancel"); LgDialogClose("Empty Trash", variant = LgDialogVariant.Solid, value = "confirm") }
    }

    GalleryLabel("Toast: the stack (press the pile to open the list); success / info / warning / error / loading / promise / update")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassButton({ LgToast("Event created") }, size = LgButtonSize.Sm) { Text("Toast") }
        GlassButton({ LgToast.success("Changes saved", "Friday at 10:00") }, size = LgButtonSize.Sm) { Text("Success") }
        GlassButton({ LgToast.info("Heads up", "Sync runs at midnight") }, size = LgButtonSize.Sm) { Text("Info") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassButton({ LgToast.warning("Battery low") }, size = LgButtonSize.Sm) { Text("Warning") }
        GlassButton({ LgToast.error("Could not send") }, size = LgButtonSize.Sm) { Text("Error") }
        GlassButton({ LgToast("Message archived", action = LgToastAction("Undo") { LgToast.info("Restored") }) }, size = LgButtonSize.Sm) { Text("Action") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassButton({
            scope.launch { runCatching { LgToast.promise(loading = "Saving…", success = { "Saved" }, error = { "Could not save" }) { delay(1800) } } }
        }, size = LgButtonSize.Sm) { Text("Promise") }
        GlassButton({
            scope.launch { val id = LgToast.loading("Uploading…"); delay(1500); LgToast.update(id, "Uploaded", type = LgToastType.Success) }
        }, size = LgButtonSize.Sm) { Text("Loading, update") }
        GlassButton({ LgToast.dismiss() }, size = LgButtonSize.Sm) { Text("Dismiss all") }
    }
    // Once, near the root.
    LgToaster(title = "Notifications")
}

@Composable
private fun GalleryLabel(text: String) {
    Text(text, color = Color.White, fontSize = 12.sp, modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
}
