package org.mobilemeshflasher.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import org.mobilemeshflasher.app.online.LogToSend

/** What can be done with a log. [onSend] is there for a log MeshOMatic can do something with: that of a Conduit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LogButtons(onCopy: () -> Unit, onShare: () -> Unit, copy: String = "Copy", onSend: (() -> Unit)? = null) = FlowRow {
    LinkButton(copy, image = Icon.Copy, onClick = onCopy)
    LinkButton("Share", image = Icon.Share, onClick = onShare)
    if (onSend != null) LinkButton("Send to MeshOMatic", Modifier.tag("sendLog"), Icon.Cloud, onClick = onSend)
}

class SendLogActions(val type: (String) -> Unit, val paste: () -> Unit, val openSite: () -> Unit, val send: () -> Unit, val close: () -> Unit)

/** Sends a log to MeshOMatic, for a person with an account there. */
@Composable
fun SendLog(l: LogToSend, act: SendLogActions) {
    if (l.sent != null) return Sheet("The log is sent", act.close, Icon.CheckRing, Ink.Green, buttons = { MainButton("Done", Modifier.weight(1f).tag("logDone"), onClick = act.close) }) {
        Body(l.sent, modifier = Modifier.tag("logSent"))
        Small("You can see it and delete it on the page where you made the code. MeshOMatic deletes it by itself after 90 days.")
    }
    Sheet("Send this log to MeshOMatic", act.close, Icon.Cloud, buttons = {
        SideButton("Cancel", Modifier.weight(0.7f), enabled = !l.busy, onClick = act.close)
        MainButton("Send", Modifier.weight(1f).tag("sendNow"), enabled = !l.busy, onClick = act.send)
    }) {
        Body("For when they are helping you, or something went wrong with a Conduit. You need an account there.")
        Instruction(1, "Open the site and sign in. Under “App debug logs”, tap “Make an upload code”, and copy the code.")
        SideButton("Open the site", Modifier.fillMaxWidth().tag("codePage"), Icon.Outside, !l.busy, onClick = act.openSite)
        Instruction(2, "Come back here, paste it, and tap Send.")
        Entry(l.code, act.type, Modifier.tag("uploadCode"), "Upload code", "K7QX-2PMD", "Good for 15 minutes and five logs", l.problem, enabled = !l.busy,
            keyboard = KeyboardOptions(KeyboardCapitalization.Characters, false, imeAction = ImeAction.Send), actions = KeyboardActions(onSend = { act.send() }),
            trailing = { LinkButton("Paste", Modifier.tag("pasteCode"), enabled = !l.busy, onClick = act.paste) })
        if (l.busy) Row(Modifier.padding(top = 2.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), Ink.Blue, 2.2.dp); Small("Sending…") }
        Small("What goes: the log of ${l.of} as you see it here, with the app's version and the phone's model on top" + (if (l.publicKey != null) ", and the Conduit's public key" else "") + ". Network names, passwords, codes and places are not in it. Only you and MeshOMatic's admins can read it there.")
    }
}
