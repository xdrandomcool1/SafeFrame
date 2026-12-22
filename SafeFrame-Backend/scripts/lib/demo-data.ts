/**
 * demo-data.ts — a SafeFrame diszpécser demo törzsadatai. A scripts/demo-seed.ts írja ki
 * data/demo-seed.json-ba, a szerver SF_DEMO_MODE=true mellett onnan tölti be
 * (src/dispatcher/demo-seed-loader.ts).
 *
 * CSAK DEMÓ: kitalált gyerekek, szemtanúk és üzenetek. Egység (rendőr, mentő) nincs benne, mert a
 * rendszer 4.1.0 óta nem küld és nem szimulál egységet. A térkép intézményei nem innen jönnek,
 * hanem a data/hu-pois.geojson-ból (OpenStreetMap).
 *
 * Minden entitás determinisztikus `demo-*` azonosítót kap, így az újrafuttatás nem duplikál.
 */

export type IncidentStatus = 'active' | 'resolved';

export interface DemoIncident {
  id: string;
  alias: string;
  city: string;
  lat: number;
  lon: number;
  status: IncidentStatus;
  /** `high` = SOS; `request` = a gyerek csendes jelentkezése (§11b), nem SOS. */
  severity: 'high' | 'request';
  createdAt: number;
}

export interface WitnessReport {
  id: string;
  incidentId: string;
  lat: number;
  lon: number;
  /** Relatív út a SafeFrame-Backend/data mappához képest. */
  photo: string | null;
  note: string;
  createdAt: number;
}

export interface ChatMessage {
  id: string;
  incidentId: string;
  from: 'dispatcher' | 'witness' | 'family';
  text: string;
  createdAt: number;
}

export interface DemoSeed {
  version: 2;
  demo: true;
  generatedAt: number;
  incidents: DemoIncident[];
  witnessReports: WitnessReport[];
  chatMessages: ChatMessage[];
}

const MIN = 60_000;

/** `now`-hoz képest relatív időbélyegek, hogy a demo bármikor indítva frissnek látsszon. */
export function buildDemoSeed(now = Date.now()): DemoSeed {
  const incidents: DemoIncident[] = [
    {
      id: 'demo-inc-budapest-1',
      alias: 'Lili (demó)',
      city: 'Budapest',
      lat: 47.4977,
      lon: 19.0547, // Deák Ferenc tér
      status: 'active',
      severity: 'high',
      createdAt: now - 5 * MIN,
    },
    {
      id: 'demo-inc-debrecen-1',
      alias: 'Marci (demó)',
      city: 'Debrecen',
      lat: 47.5312,
      lon: 21.6244, // Kossuth tér
      status: 'active',
      severity: 'high',
      createdAt: now - 12 * MIN,
    },
    {
      id: 'demo-inc-szeged-1',
      alias: 'Hanna (demó)',
      city: 'Szeged',
      lat: 46.2533,
      lon: 20.1483, // Széchenyi tér
      status: 'active',
      severity: 'request',
      createdAt: now - 18 * MIN,
    },
    {
      id: 'demo-inc-pecs-1',
      alias: 'Áron (demó)',
      city: 'Pécs',
      lat: 46.0763,
      lon: 18.2281, // Széchenyi tér
      status: 'resolved',
      severity: 'high',
      createdAt: now - 60 * MIN,
    },
  ];

  const witnessReports: WitnessReport[] = [
    {
      id: 'demo-witness-1',
      incidentId: 'demo-inc-budapest-1',
      lat: 47.4983,
      lon: 19.0539,
      photo: 'witness-photos/demo-1.jpg',
      note: 'Egy gyerek egyedül áll a metrólejárónál, ijedtnek tűnik.',
      createdAt: now - 3 * MIN,
    },
    {
      id: 'demo-witness-2',
      incidentId: 'demo-inc-debrecen-1',
      lat: 47.5306,
      lon: 21.6251,
      photo: 'witness-photos/demo-2.jpg',
      note: 'A villamosmegállónál láttam, a templom felé indult.',
      createdAt: now - 8 * MIN,
    },
  ];

  const chatMessages: ChatMessage[] = [
    {
      id: 'demo-chat-1',
      incidentId: 'demo-inc-budapest-1',
      from: 'dispatcher',
      text: 'Köszönjük a jelentést. Most is látja a gyereket?',
      createdAt: now - 2 * MIN,
    },
    {
      id: 'demo-chat-2',
      incidentId: 'demo-inc-budapest-1',
      from: 'witness',
      text: 'Igen, a lejárat mellett áll, nálam telefon van.',
      createdAt: now - 90_000,
    },
    {
      id: 'demo-chat-3',
      incidentId: 'demo-inc-budapest-1',
      from: 'dispatcher',
      text: 'Köszönöm. Maradjon biztonságos távolságban, és írjon, ha elindul.',
      createdAt: now - 60_000,
    },
  ];

  return { version: 2, demo: true, generatedAt: now, incidents, witnessReports, chatMessages };
}
