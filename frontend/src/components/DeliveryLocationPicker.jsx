import { useCallback, useState } from 'react';
import { getGoogleMapsApiKey } from '../utils/googleMaps.js';
import { AlertIcon } from './Icons.jsx';
import GoogleDeliveryLocationPicker from './GoogleDeliveryLocationPicker.jsx';
import LeafletDeliveryLocationPicker, {
  EMPTY_DELIVERY_LOCATION,
} from './LeafletDeliveryLocationPicker.jsx';

export { EMPTY_DELIVERY_LOCATION };

/**
 * Provider-selection wrapper for delivery location selection.
 * Uses Google Maps Platform only when VITE_GOOGLE_MAPS_API_KEY is configured and loads cleanly;
 * otherwise keeps the existing OpenStreetMap/Esri Leaflet picker active as the safe fallback.
 */
export default function DeliveryLocationPicker(props) {
  const googleApiKey = getGoogleMapsApiKey();
  const [fallbackReason, setFallbackReason] = useState(null);

  const handleGoogleFallback = useCallback((reason) => {
    setFallbackReason(
      reason || 'Google Maps could not load. Switched to OpenStreetMap fallback.'
    );
  }, []);

  if (googleApiKey && !fallbackReason) {
    return <GoogleDeliveryLocationPicker {...props} onFallback={handleGoogleFallback} />;
  }

  return (
    <div className="space-y-2">
      {fallbackReason ? (
        <div
          role="status"
          className="flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-800"
        >
          <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
          <span>{fallbackReason}</span>
        </div>
      ) : null}
      <LeafletDeliveryLocationPicker {...props} />
    </div>
  );
}
