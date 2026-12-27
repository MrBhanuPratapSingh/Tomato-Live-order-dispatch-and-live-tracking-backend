import L from 'leaflet';

export const OSM_TILE_URL = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png';
export const OSM_TILE_ATTRIBUTION =
  '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors';
export const OSM_MAX_ZOOM = 19;

// Public Esri World Imagery + road labels overlay (no API key required; keep attribution).
export const SATELLITE_TILE_URL =
  'https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}';
export const SATELLITE_TILE_ATTRIBUTION =
  'Tiles &copy; Esri &mdash; Source: Esri, Maxar, Earthstar Geographics, and the GIS User Community';
export const SATELLITE_LABELS_URL =
  'https://server.arcgisonline.com/ArcGIS/rest/services/Reference/World_Transportation/MapServer/tile/{z}/{y}/{x}';
export const PLACES_LABELS_URL =
  'https://server.arcgisonline.com/ArcGIS/rest/services/Reference/World_Boundaries_and_Places/MapServer/tile/{z}/{y}/{x}';
export const LABELS_ATTRIBUTION = 'Labels &copy; Esri';
export const LABELS_MAX_NATIVE_ZOOM = 17;
export const SATELLITE_MAX_ZOOM = 19;

export function isValidCoordinates(latitude, longitude) {
  return (
    typeof latitude === 'number' &&
    typeof longitude === 'number' &&
    Number.isFinite(latitude) &&
    Number.isFinite(longitude) &&
    latitude >= -90 &&
    latitude <= 90 &&
    longitude >= -180 &&
    longitude <= 180
  );
}

export function isValidPoint(point) {
  return point != null && isValidCoordinates(point.latitude, point.longitude);
}

export function createPinIcon({ bgColor, borderColor = '#ffffff', label, pulse = false }) {
  const pulseRing = pulse
    ? `<span style="position:absolute;inset:-4px;border-radius:9999px;background:${bgColor};opacity:0.28;"></span>`
    : '';
  return L.divIcon({
    className: 'tomato-live-marker',
    html: `<div style="position:relative;width:30px;height:30px;display:flex;align-items:center;justify-content:center;">
      ${pulseRing}
      <div style="position:relative;width:28px;height:28px;border-radius:9999px;background:${bgColor};border:2px solid ${borderColor};color:#ffffff;font-size:12px;font-weight:700;display:flex;align-items:center;justify-content:center;box-shadow:0 2px 8px rgba(15,23,42,0.28);">${label}</div>
    </div>`,
    iconSize: [30, 30],
    iconAnchor: [15, 15],
    popupAnchor: [0, -14],
  });
}

/**
 * Teardrop delivery pin anchored strictly at its bottom tip so the exact street
 * or building corner underneath stays visible while dragging.
 */
export function createDeliveryPinIcon({ bgColor = '#dc2626', borderColor = '#ffffff' } = {}) {
  return L.divIcon({
    className: 'tomato-delivery-pin',
    html: `<div style="position:relative;width:32px;height:42px;display:flex;align-items:flex-start;justify-content:center;filter:drop-shadow(0 3px 5px rgba(15,23,42,0.35));">
      <svg xmlns="http://www.w3.org/2000/svg" width="32" height="42" viewBox="0 0 32 42" aria-hidden="true">
        <path d="M16 1C7.716 1 1 7.716 1 16c0 10.667 13.09 23.148 14.356 24.324a.95.95 0 0 0 1.288 0C17.91 39.148 31 26.667 31 16 31 7.716 24.284 1 16 1z" fill="${bgColor}" stroke="${borderColor}" stroke-width="2"/>
        <circle cx="16" cy="16" r="5.5" fill="${borderColor}"/>
      </svg>
    </div>`,
    iconSize: [32, 42],
    iconAnchor: [16, 41],
    popupAnchor: [0, -38],
  });
}
