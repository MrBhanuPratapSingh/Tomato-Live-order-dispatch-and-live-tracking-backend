import { useEffect, useMemo } from 'react';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { MapContainer, Marker, Popup, TileLayer, useMap } from 'react-leaflet';

function isValidPoint(point) {
  return (
    point != null &&
    typeof point.latitude === 'number' &&
    typeof point.longitude === 'number' &&
    Number.isFinite(point.latitude) &&
    Number.isFinite(point.longitude) &&
    point.latitude >= -90 &&
    point.latitude <= 90 &&
    point.longitude >= -180 &&
    point.longitude <= 180
  );
}

function createPinIcon({ bgColor, borderColor, label, pulse = false }) {
  const pulseRing = pulse
    ? `<span style="position:absolute;inset:-4px;border-radius:9999px;background:${bgColor};opacity:0.35;"></span>`
    : '';
  return L.divIcon({
    className: 'tomato-live-marker',
    html: `<div style="position:relative;width:30px;height:30px;display:flex;align-items:center;justify-content:center;">
      ${pulseRing}
      <div style="position:relative;width:28px;height:28px;border-radius:9999px;background:${bgColor};border:2px solid ${borderColor};color:#ffffff;font-size:12px;font-weight:700;display:flex;align-items:center;justify-content:center;box-shadow:0 2px 8px rgba(0,0,0,0.45);">${label}</div>
    </div>`,
    iconSize: [30, 30],
    iconAnchor: [15, 15],
    popupAnchor: [0, -14],
  });
}

const RESTAURANT_ICON = createPinIcon({
  bgColor: '#d97706',
  borderColor: '#fef3c7',
  label: 'R',
});

const DESTINATION_ICON = createPinIcon({
  bgColor: '#10b981',
  borderColor: '#d1fae5',
  label: 'D',
});

const RIDER_ICON = createPinIcon({
  bgColor: '#e11d48',
  borderColor: '#ffe4e6',
  label: 'B',
  pulse: true,
});

function FitBoundsController({ positions }) {
  const map = useMap();

  const signature = positions.map(([lat, lon]) => `${lat.toFixed(5)},${lon.toFixed(5)}`).join('|');

  useEffect(() => {
    if (!map || positions.length === 0) {
      return;
    }
    if (positions.length === 1) {
      map.setView(positions[0], 15, { animate: true });
      return;
    }
    const bounds = L.latLngBounds(positions);
    map.fitBounds(bounds, { padding: [48, 48], maxZoom: 16 });
  }, [map, signature]); // eslint-disable-line react-hooks/exhaustive-deps

  return null;
}

export default function OrderTrackingMap({
  restaurantLocation,
  deliveryLocation,
  riderLocation,
  riderOnline,
}) {
  const hasRestaurant = isValidPoint(restaurantLocation);
  const hasDelivery = isValidPoint(deliveryLocation);
  const hasLiveRider = Boolean(riderOnline) && isValidPoint(riderLocation);

  const positions = useMemo(() => {
    const list = [];
    if (hasRestaurant) {
      list.push([restaurantLocation.latitude, restaurantLocation.longitude]);
    }
    if (hasDelivery) {
      list.push([deliveryLocation.latitude, deliveryLocation.longitude]);
    }
    if (hasLiveRider) {
      list.push([riderLocation.latitude, riderLocation.longitude]);
    }
    return list;
  }, [hasRestaurant, hasDelivery, hasLiveRider, restaurantLocation, deliveryLocation, riderLocation]);

  if (positions.length === 0) {
    return (
      <div className="flex h-72 items-center justify-center rounded-xl border border-slate-800 bg-slate-950/80 px-6 text-center sm:h-96">
        <div className="space-y-1">
          <p className="text-sm font-medium text-slate-300">Map coordinates unavailable</p>
          <p className="text-xs text-slate-500">
            Locations will appear automatically once restaurant, delivery, or live rider coordinates are available.
          </p>
        </div>
      </div>
    );
  }

  return (
    <div className="overflow-hidden rounded-xl border border-slate-800 bg-slate-950">
      <div className="h-72 w-full sm:h-96">
        <MapContainer
          center={positions[0]}
          zoom={14}
          scrollWheelZoom
          className="h-full w-full"
        >
          <TileLayer
            attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
            url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
          />

          <FitBoundsController positions={positions} />

          {hasRestaurant ? (
            <Marker
              position={[restaurantLocation.latitude, restaurantLocation.longitude]}
              icon={RESTAURANT_ICON}
            >
              <Popup>
                <div className="text-xs">
                  <div className="font-semibold">Restaurant pickup</div>
                  <div>
                    {restaurantLocation.latitude.toFixed(5)}, {restaurantLocation.longitude.toFixed(5)}
                  </div>
                </div>
              </Popup>
            </Marker>
          ) : null}

          {hasDelivery ? (
            <Marker
              position={[deliveryLocation.latitude, deliveryLocation.longitude]}
              icon={DESTINATION_ICON}
            >
              <Popup>
                <div className="text-xs">
                  <div className="font-semibold">Delivery destination</div>
                  <div>
                    {deliveryLocation.latitude.toFixed(5)}, {deliveryLocation.longitude.toFixed(5)}
                  </div>
                </div>
              </Popup>
            </Marker>
          ) : null}

          {hasLiveRider ? (
            <Marker
              position={[riderLocation.latitude, riderLocation.longitude]}
              icon={RIDER_ICON}
            >
              <Popup>
                <div className="text-xs">
                  <div className="font-semibold">Assigned rider (live)</div>
                  <div>
                    {riderLocation.latitude.toFixed(5)}, {riderLocation.longitude.toFixed(5)}
                  </div>
                </div>
              </Popup>
            </Marker>
          ) : null}
        </MapContainer>
      </div>

      <div className="flex flex-wrap items-center gap-4 border-t border-slate-800 bg-slate-900/60 px-4 py-2.5 text-xs text-slate-300">
        <span className="inline-flex items-center gap-1.5">
          <span className="inline-flex h-4 w-4 items-center justify-center rounded-full bg-amber-600 text-[10px] font-bold text-white">
            R
          </span>
          Restaurant
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span className="inline-flex h-4 w-4 items-center justify-center rounded-full bg-emerald-500 text-[10px] font-bold text-white">
            D
          </span>
          Destination
        </span>
        <span className="inline-flex items-center gap-1.5">
          <span
            className={`inline-flex h-4 w-4 items-center justify-center rounded-full text-[10px] font-bold text-white ${
              hasLiveRider ? 'bg-rose-600' : 'bg-slate-600'
            }`}
          >
            B
          </span>
          {hasLiveRider ? 'Rider (Live)' : 'Rider (Unavailable)'}
        </span>
      </div>
    </div>
  );
}
