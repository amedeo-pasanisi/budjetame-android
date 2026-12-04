package com.budjetame.android.ui.maps

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.budjetame.android.R
import com.budjetame.android.data.transaction.DEFAULT_MAP_CENTER
import com.budjetame.android.data.transaction.LatLng
import com.budjetame.android.data.transaction.Place
import com.budjetame.android.ui.common.UiText
import com.budjetame.android.ui.common.resolve
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.MapView
import com.google.android.gms.maps.model.LatLng as GoogleLatLng
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.libraries.places.api.Places
import com.google.android.libraries.places.api.model.Place as GooglePlace
import com.google.android.libraries.places.api.net.FetchPlaceRequest
import com.google.android.libraries.places.api.net.PlacesClient
import com.google.android.libraries.places.widget.PlaceAutocomplete
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * The Google Maps adapter (ADR-0004 parity): a real Google map with place
 * search, behind the same `{ position, onPick }` contract as the free
 * picker. Search richness lives here, not in the interface: the search
 * button opens the Places SDK's autocomplete screen, and a search pick
 * reports the Place's name and place_id alongside the coordinates
 * (ADR-0005) — only when the result carries both, like the web adapter. A
 * tap on a map POI reports its name and place_id (the POI click carries
 * them for free); a bare-map tap reports coordinates alone. Only this
 * adapter produces a Place — the free picker's taps, GPS, and imports stay
 * coordinates-only.
 */
@Composable
fun GoogleMapPicker(
    apiKey: String,
    position: LatLng?,
    onPick: (LatLng, Place?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // The failure's reason sentence; the full message is resolved at render
    // time, in the Account Locale (ADR-0010).
    var loadError by remember { mutableStateOf<UiText?>(null) }
    // Why the last place search failed, as Google said it: the autocomplete
    // screen itself only says the results could not load.
    var searchError by remember { mutableStateOf<String?>(null) }

    // Places.initialize is process-global and throws on a bad key; the
    // facade has already validated the key's presence, so a failure here is
    // an environment problem and should fail loudly, like the web adapter.
    // The app is single-locale (like its currency and timezone): place names
    // come back in Italian regardless of the device's language, so the
    // initialization asks for it explicitly — the web's language=it.
    // Places API (New): the legacy Places API refused the Android key's
    // searches ("Impossibile caricare i risultati di ricerca"), while the
    // key is authorized for Places API (New).
    val placesInitialized = remember(apiKey) {
        runCatching {
            Places.initializeWithNewPlacesApiEnabled(context.applicationContext, apiKey, Locale.ITALY)
        }.isSuccess
    }
    val placesClient: PlacesClient? = remember(placesInitialized) {
        if (placesInitialized) runCatching { Places.createClient(context) }.getOrNull() else null
    }
    // A search pick is the prediction the new-API autocomplete screen
    // returns, then one fetchPlace for its coordinates in the same session.
    // The legacy Autocomplete screen called the legacy Places API, which
    // refuses this key ("Impossibile caricare i risultati di ricerca").
    val autocompleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val intent = result.data
        if (result.resultCode == Activity.RESULT_CANCELED) return@rememberLauncherForActivityResult
        if (result.resultCode != Activity.RESULT_OK || intent == null) {
            val status = intent?.let { runCatching { PlaceAutocomplete.getResultStatusFromIntent(it) }.getOrNull() }
            searchError = status?.statusMessage ?: status?.toString() ?: ""
            return@rememberLauncherForActivityResult
        }
        val prediction = runCatching { PlaceAutocomplete.getPredictionFromIntent(intent) }.getOrNull()
            ?: return@rememberLauncherForActivityResult
        val client = placesClient ?: return@rememberLauncherForActivityResult
        val request = FetchPlaceRequest.builder(
            prediction.placeId,
            listOf(GooglePlace.Field.DISPLAY_NAME, GooglePlace.Field.ID, GooglePlace.Field.LOCATION),
        ).apply {
            runCatching { PlaceAutocomplete.getSessionTokenFromIntent(intent) }.getOrNull()?.let(::setSessionToken)
        }.build()
        client.fetchPlace(request)
            .addOnSuccessListener { response ->
                searchError = null
                val picked = response.place
                val latLng = picked.location ?: return@addOnSuccessListener
                val name = picked.displayName
                val placeId = picked.id
                // A search pick produces a Place only when the result carries
                // both name and place_id (the web adapter's rule); anything
                // less stays a coordinates-only pick.
                val place = if (!name.isNullOrEmpty() && !placeId.isNullOrEmpty()) {
                    Place(name, placeId)
                } else {
                    null
                }
                onPick(LatLng(latLng.latitude, latLng.longitude), place)
            }
            .addOnFailureListener { error -> searchError = error.message ?: error.javaClass.simpleName }
    }

    Column(modifier = modifier) {
        OutlinedButton(
            onClick = {
                if (placesClient != null) {
                    // The autocomplete screen shows its own load errors; a
                    // failed result says Google's reason under the button.
                    runCatching {
                        autocompleteLauncher.launch(PlaceAutocomplete.createIntent(context) {})
                    }
                }
            },
            enabled = placesClient != null && loadError == null,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(stringResource(R.string.maps_search_place))
        }
        searchError?.let { reason ->
            Text(
                text = stringResource(R.string.maps_search_failed, reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        val mapView = remember(context) {
            MapView(context).apply { onCreate(null) }
        }
        var googleMap by remember { mutableStateOf<GoogleMap?>(null) }
        DisposableEffect(mapView) {
            mapView.onResume()
            onDispose {
                mapView.onPause()
                mapView.onDestroy()
            }
        }
        LaunchedEffect(mapView) {
            try {
                mapView.getMapAsync { map ->
                    val center = position ?: DEFAULT_MAP_CENTER
                    map.moveCamera(
                        CameraUpdateFactory.newLatLngZoom(
                            GoogleLatLng(center.lat, center.lng),
                            if (position == null) 6f else 15f,
                        ),
                    )
                    map.addMarker(MarkerOptions().position(GoogleLatLng(center.lat, center.lng)))
                    map.setOnMapClickListener { tapped ->
                        // Bare-map tap: coordinates-only (ADR-0005).
                        onPick(LatLng(tapped.latitude, tapped.longitude), null)
                    }
                    map.setOnPoiClickListener { poi ->
                        // A tap on a POI carries its name and place_id for
                        // free — the Android counterpart of the web's
                        // place_id-carrying map click.
                        onPick(
                            LatLng(poi.latLng.latitude, poi.latLng.longitude),
                            Place(poi.name, poi.placeId),
                        )
                    }
                    googleMap = map
                }
            } catch (error: Exception) {
                loadError = error.message?.let(UiText::Raw) ?: UiText.of(R.string.maps_reason_could_not_start)
            }
        }
        // Fail loudly when the map never becomes ready (no Google Play
        // services, a revoked key, a firewall): the web adapter times out
        // its script load the same way.
        LaunchedEffect(mapView) {
            delay(MAP_READY_TIMEOUT_MILLIS)
            if (googleMap == null && loadError == null) {
                loadError = UiText.of(R.string.maps_reason_not_ready)
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            AndroidView(factory = { mapView }, modifier = Modifier.fillMaxWidth())
            when {
                loadError != null -> {
                    Text(
                        text = stringResource(R.string.maps_google_load_failed, loadError!!.resolve()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(16.dp),
                    )
                }
                googleMap == null -> {
                    Text(
                        text = stringResource(R.string.maps_loading_google),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(16.dp),
                    )
                }
            }
        }
    }
}

private const val MAP_READY_TIMEOUT_MILLIS = 20_000L
