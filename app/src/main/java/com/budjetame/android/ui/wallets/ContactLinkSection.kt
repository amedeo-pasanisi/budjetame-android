package com.budjetame.android.ui.wallets

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.budjetame.android.R
import com.budjetame.android.data.api.WalletDto
import com.budjetame.android.ui.common.fieldErrorSupportingText
import com.budjetame.android.ui.common.resolve
import kotlinx.coroutines.launch

private val RED_600 = Color(0xFFDC2626)
private val RED_200 = Color(0xFFFECACA)

/** What the Contact link section's buttons call (issue #92); a host that
 * passes none to [WalletModal] shows no section. */
class ContactLinkActions(
    /** The web host the invitation link points at ([webOriginOf]). */
    val webOrigin: String,
    val onNameChange: (String) -> Unit,
    val onCreate: () -> Unit,
    val onRevoke: () -> Unit,
    val onCut: () -> Unit,
    /** "Create a new link" under a pending invitation: opens the name prompt. */
    val onNewLink: () -> Unit = {},
)

/**
 * The Contact link part of a Contact Wallet's modal (issue #92, web #155's
 * ContactLinkSection), in one of three states the Wallet itself says:
 * linked — the other person's name and Cut link; an invitation pending —
 * the link in full, Copy, the Android share sheet and Revoke; otherwise
 * invite — the name I go by and "Create invitation link". Revoke and Cut
 * confirm with a second tap. The link opens in the browser, where the web
 * accepts it.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ContactLinkSection(
    wallet: WalletDto,
    state: ContactLinkState,
    actions: ContactLinkActions,
) {
    HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
    Text(
        text = stringResource(R.string.contact_link_title),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
    )

    val invitation = wallet.invitation
    val linkedName = linkedNameOf(wallet)
    when {
        linkedName != null -> {
            Text(
                text = stringResource(R.string.contact_link_linked, linkedName),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp).testTag("contact-link-linked"),
            )
            Hint(stringResource(R.string.contact_link_linked_hint, linkedName))
            DangerButton(
                label = stringResource(
                    when {
                        state.busy -> R.string.contact_link_cutting
                        state.confirming -> R.string.contact_link_cut_confirm
                        else -> R.string.contact_link_cut
                    },
                ),
                armed = state.confirming,
                enabled = !state.busy,
                onClick = actions.onCut,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("contact-link-cut"),
            )
            if (state.confirming) Hint(stringResource(R.string.contact_link_cut_hint))
        }

        invitation != null -> {
            val link = invitationLink(actions.webOrigin, invitation.token)
            // Which link was copied, not a flag: a replacing link must not
            // inherit the "Copied" of the one before.
            var copiedLink by remember { mutableStateOf<String?>(null) }
            val clipboard = LocalClipboard.current
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            val label = stringResource(R.string.contact_link_invitation_label)
            Hint(stringResource(R.string.contact_link_invitation_hint, wallet.name, invitation.inviter_name))
            OutlinedTextField(
                value = link,
                onValueChange = {},
                readOnly = true,
                label = { Text(label) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("contact-link-invitation"),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, link)))
                            copiedLink = link
                        }
                    },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text(stringResource(R.string.contact_link_invitation_copy)) }
                OutlinedButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, link)
                        }
                        runCatching { context.startActivity(Intent.createChooser(send, null)) }
                    },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text(stringResource(R.string.contact_link_invitation_share)) }
                DangerButton(
                    label = stringResource(
                        when {
                            state.busy -> R.string.contact_link_revoking
                            state.confirming -> R.string.contact_link_revoke_confirm
                            else -> R.string.contact_link_revoke
                        },
                    ),
                    armed = state.confirming,
                    enabled = !state.busy,
                    onClick = actions.onRevoke,
                    modifier = Modifier.testTag("contact-link-revoke"),
                )
                if (copiedLink == link) {
                    Text(
                        text = stringResource(R.string.contact_link_invitation_copied),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            }
            if (state.confirming) Hint(stringResource(R.string.contact_link_revoke_hint))
            // Creating another replaces it (issue #92): the name prompt again.
            if (state.replacing) {
                Hint(stringResource(R.string.contact_link_new_hint))
                InviteNamePrompt(state, actions)
            } else {
                TextButton(
                    onClick = actions.onNewLink,
                    enabled = !state.busy,
                    modifier = Modifier.padding(top = 4.dp).testTag("contact-link-new"),
                ) { Text(stringResource(R.string.contact_link_new)) }
            }
        }

        else -> {
            Hint(stringResource(R.string.contact_link_invite_hint, wallet.name))
            InviteNamePrompt(state, actions)
        }
    }

    state.error?.let { error ->
        Text(
            text = error.resolve(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** The backend's limit on the name I go by (1..80 characters). */
private const val INVITE_NAME_MAX = 80

/** The name I go by and "Create invitation link": the first invitation's,
 * and a new link's in place of a pending one. */
@Composable
private fun InviteNamePrompt(state: ContactLinkState, actions: ContactLinkActions) {
    val nameError = state.fieldErrors[WalletFields.INVITE_NAME]
    OutlinedTextField(
        value = state.name,
        onValueChange = { if (it.length <= INVITE_NAME_MAX) actions.onNameChange(it) },
        label = { Text(stringResource(R.string.contact_link_invite_name)) },
        singleLine = true,
        isError = nameError != null,
        supportingText = fieldErrorSupportingText(nameError),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { actions.onCreate() }),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("contact-link-name"),
    )
    Hint(stringResource(R.string.contact_link_invite_name_hint))
    OutlinedButton(
        onClick = actions.onCreate,
        enabled = !state.busy,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("contact-link-create"),
    ) {
        Text(
            stringResource(
                if (state.busy) R.string.contact_link_invite_creating else R.string.contact_link_invite_create,
            ),
        )
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}

/** Revoke and Cut: red outline, solid red once armed for the second tap. */
@Composable
private fun DangerButton(
    label: String,
    armed: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = if (armed) {
            ButtonDefaults.buttonColors(containerColor = RED_600, contentColor = Color.White)
        } else {
            ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = RED_600)
        },
        border = if (armed) null else BorderStroke(1.dp, RED_200),
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 12.dp),
        modifier = modifier,
    ) { Text(label) }
}
