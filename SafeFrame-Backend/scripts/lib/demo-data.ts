/**
 * demo-data.ts — a SafeFrame diszpécser demo törzsadatai (egy helyen, hogy a seed script,
 * a backend demo-mód betöltője és a dokumentáció ugyanazt a szerződést használja).
 *
 * Minden entitás determinisztikus `demo-*` azonosítót kap, így a seed újrafuttatása
 * NEM duplikál (fájl módban felülír, HTTP módban a meglévőt kihagyja).
 *
 * A koordináták valós magyar kórházak / rendőrőrsök hozzávetőleges pontjai (OSM-alapú demo).
 */

export type IncidentStatus = 'active' | 'dispatched' | 'on_scene' | 'resolved';
export type UnitType = 'police' | 'ambulance';
export type UnitStatus = 'en_route' | 'on_scene' | 'available';

export interface Poi {
  id: string;
  type: 'hospital' | 'police';
  name: string;
  city: string;
  lat: number;
  lon: number;
}

export interface DemoUnit {
  id: string;
  incidentId: string;
  type: UnitType;
  label: string;
  lat: number;
  lon: number;
  status: UnitStatus;
  /** km/h – a szimulált mozgáshoz a dashboardon. */
  speedKmh: number;
}

export interface DemoIncident {
  id: string;
  alias: string;
  city: string;
  address: string;
  lat: number;
  lon: number;
  status: IncidentStatus;
  severity: 'high' | 'medium';
  createdAt: number;
  resolvedAt: number | null;
}

export interface WitnessReport {
  id: string;
  incidentId: string;
  alias: string;
  lat: number;
  lon: number;
  /** Relatív út a SafeFrame-Backend/data mappához képest; null = fotó nélküli jelentés. */
  photo: string | null;
  note: string;
  createdAt: number;
}

export interface ChatMessage {
  id: string;
  incidentId: string;
  from: 'dispatcher' | 'witness';
  text: string;
  createdAt: number;
}

export interface DemoSeed {
  version: 1;
  demo: true;
  generatedAt: number;
  dispatcherToken: string;
  pois: Poi[];
  incidents: DemoIncident[];
  units: DemoUnit[];
  witnessReports: WitnessReport[];
  chatMessages: ChatMessage[];
}

export const DEMO_DISPATCHER_TOKEN = 'demo-dispatcher-token-2026';

const MIN = 60_000;
const HOUR = 60 * MIN;

/** Valós magyar kórházak és rendőrőrsök (hozzávetőleges OSM koordináták). */
export const DEMO_POIS: Poi[] = [
  // Budapest
  { id: 'poi-bp-semmelweis', type: 'hospital', name: 'Semmelweis Egyetem – Klinikák', city: 'Budapest', lat: 47.4836, lon: 19.0897 },
  { id: 'poi-bp-peterfy', type: 'hospital', name: 'Péterfy Sándor utcai Kórház', city: 'Budapest', lat: 47.5097, lon: 19.0616 },
  { id: 'poi-bp-szent-imre', type: 'hospital', name: 'Szent Imre Egyetemi Oktatókórház', city: 'Budapest', lat: 47.4647, lon: 19.0286 },
  { id: 'poi-bp-brfk', type: 'police', name: 'BRFK Központ (Teve utca)', city: 'Budapest', lat: 47.4997, lon: 19.0786 },
  { id: 'poi-bp-vii-rk', type: 'police', name: 'VII. kerületi Rendőrkapitányság', city: 'Budapest', lat: 47.4989, lon: 19.0616 },
  // Debrecen
  { id: 'poi-deb-kenezy', type: 'hospital', name: 'Kenézy Gyula Egyetemi Kórház', city: 'Debrecen', lat: 47.5306, lon: 21.6289 },
  { id: 'poi-deb-klinika', type: 'hospital', name: 'DE Klinikai Központ (Nagyerdei krt.)', city: 'Debrecen', lat: 47.5436, lon: 21.6156 },
  { id: 'poi-deb-mrfk', type: 'police', name: 'Hajdú-Bihar MRFK Debrecen', city: 'Debrecen', lat: 47.5286, lon: 21.6316 },
  // Szeged
  { id: 'poi-szeged-klinika', type: 'hospital', name: 'SZTE Szent-Györgyi Albert Klinikai Központ', city: 'Szeged', lat: 46.253, lon: 20.1478 },
  { id: 'poi-szeged-rk', type: 'police', name: 'Csongrád-Csanád MRFK Szeged', city: 'Szeged', lat: 46.2486, lon: 20.1389 },
  // Pécs
  { id: 'poi-pecs-klinika', type: 'hospital', name: 'PTE Klinikai Központ', city: 'Pécs', lat: 46.0797, lon: 18.2306 },
  { id: 'poi-pecs-mrfk', type: 'police', name: 'Baranya MRFK Pécs (Rákóczi út)', city: 'Pécs', lat: 46.0736, lon: 18.2256 },
];

/**
 * A demo incidensek felépítése. `now`-hoz képest relativ időbélyegek, hogy a demo
 * bármikor futtatva "frissnek" látszódjon.
 */
export function buildDemoSeed(now = Date.now()): DemoSeed {
  const incidents: DemoIncident[] = [
    {
      id: 'demo-inc-budapest-1',
      alias: 'Demo Gyerek – Budapest',
      city: 'Budapest',
      address: 'Budapest, Deák Ferenc tér',
      lat: 47.4979,
      lon: 19.0402,
      status: 'active',
      severity: 'high',
      createdAt: now - 5 * MIN,
      resolvedAt: null,
    },
    {
      id: 'demo-inc-debrecen-1',
      alias: 'Demo Gyerek – Debrecen',
      city: 'Debrecen',
      address: 'Debrecen, Kossuth tér',
      lat: 47.5316,
      lon: 21.6273,
      status: 'dispatched',
      severity: 'high',
      createdAt: now - 12 * MIN,
      resolvedAt: null,
    },
    {
      id: 'demo-inc-szeged-1',
      alias: 'Demo Gyerek – Szeged',
      city: 'Szeged',
      address: 'Szeged, Dóm tér',
      lat: 46.253,
      lon: 20.1414,
      status: 'on_scene',
      severity: 'medium',
      createdAt: now - 25 * MIN,
      resolvedAt: null,
    },
    {
      id: 'demo-inc-pecs-1',
      alias: 'Demo Gyerek – Pécs',
      city: 'Pécs',
      address: 'Pécs, Széchenyi tér',
      lat: 46.0727,
      lon: 18.2323,
      status: 'resolved',
      severity: 'medium',
      createdAt: now - 60 * MIN,
      resolvedAt: now - 40 * MIN,
    },
  ];

  // Egységek: a debreceni incidenshez úton lévő rendőrautó + mentő (a térképen mozognak),
  // a szegedihez már a helyszínen lévők.
  const units: DemoUnit[] = [
    {
      id: 'demo-unit-deb-police',
      incidentId: 'demo-inc-debrecen-1',
      type: 'police',
      label: 'Rendőrautó – Debrecen 1',
      lat: 47.5286,
      lon: 21.6316, // a MRFK-tól indul
      status: 'en_route',
      speedKmh: 48,
    },
    {
      id: 'demo-unit-deb-ambulance',
      incidentId: 'demo-inc-debrecen-1',
      type: 'ambulance',
      label: 'Mentő – Debrecen 2',
      lat: 47.5306,
      lon: 21.6289, // a Kenézy kórháztól indul
      status: 'en_route',
      speedKmh: 55,
    },
    {
      id: 'demo-unit-szeged-police',
      incidentId: 'demo-inc-szeged-1',
      type: 'police',
      label: 'Rendőrautó – Szeged 1',
      lat: 46.253,
      lon: 20.1414,
      status: 'on_scene',
      speedKmh: 0,
    },
  ];

  const witnessReports: WitnessReport[] = [
    {
      id: 'demo-witness-1',
      incidentId: 'demo-inc-budapest-1',
      alias: 'Szemtanú – Deák tér',
      lat: 47.4985,
      lon: 19.0395,
      photo: 'witness-photos/demo-1.jpg',
      note: 'A téren egy felnőtt férfi zaklat egy gyereket. Fotót küldök.',
      createdAt: now - 3 * MIN,
    },
    {
      id: 'demo-witness-2',
      incidentId: 'demo-inc-debrecen-1',
      alias: 'Szemtanú – Kossuth tér',
      lat: 47.531,
      lon: 21.628,
      photo: 'witness-photos/demo-2.jpg',
      note: 'Itt vagyok a Kossuth téren, látom a szirénázó autókat.',
      createdAt: now - 8 * MIN,
    },
    {
      id: 'demo-witness-3',
      incidentId: 'demo-inc-szeged-1',
      alias: 'Szemtanú – Dóm tér',
      lat: 46.2535,
      lon: 20.141,
      photo: null, // fotó nélküli jelentés is legyen a demóban
      note: 'A Dóm térnél vagyok, a rendőrök már intézkednek.',
      createdAt: now - 20 * MIN,
    },
  ];

  const chatMessages: ChatMessage[] = [
    {
      id: 'demo-chat-1',
      incidentId: 'demo-inc-budapest-1',
      from: 'dispatcher',
      text: 'Jó napot! Diszpécser vagyok. Látom a jelentését a Deák térről. Biztonságban van?',
      createdAt: now - 2 * MIN,
    },
    {
      id: 'demo-chat-2',
      incidentId: 'demo-inc-budapest-1',
      from: 'witness',
      text: 'Igen, biztonságos távolságban vagyok. Küldtem egy fotót is.',
      createdAt: now - 90 * 1000,
    },
    {
      id: 'demo-chat-3',
      incidentId: 'demo-inc-budapest-1',
      from: 'dispatcher',
      text: 'Köszönöm, megkaptam. Már úton van a rendőrautó. Maradjon vonalban!',
      createdAt: now - 60 * 1000,
    },
    {
      id: 'demo-chat-4',
      incidentId: 'demo-inc-debrecen-1',
      from: 'dispatcher',
      text: 'A mentő és a rendőrautó is úton van Ön felé. KB. 4 perc.',
      createdAt: now - 6 * MIN,
    },
  ];

  return {
    version: 1,
    demo: true,
    generatedAt: now,
    dispatcherToken: DEMO_DISPATCHER_TOKEN,
    pois: DEMO_POIS,
    incidents,
    units,
    witnessReports,
    chatMessages,
  };
}
