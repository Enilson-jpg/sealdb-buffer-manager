package tests;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import DBMS.bufferManager.IPage;
import DBMS.bufferManager.policies.AbstractBufferPolicy;
import DBMS.bufferManager.policies.FIFO;
import DBMS.bufferManager.policies.GCLOCK;
import DBMS.bufferManager.policies.LRU;
import DBMS.bufferManager.policies.MRU;

/**
 * Simulador autonomo (sem GUI) para validar a politica GCLOCK e compara-la com
 * LRU e FIFO em diferentes cargas de trabalho sinteticas.
 *
 * <p>O simulador reproduz o fluxo do BufferManager: para cada referencia de
 * pagina chama {@code find(id)}; em caso de miss cria uma pagina nova (tipo
 * READ) e chama {@code insert(page)}. As estatisticas (hit/miss) sao mantidas
 * pela propria politica. Como usamos paginas de leitura e o modo "in-memory"
 * desligado, nenhuma dependencia do Kernel/file manager e acionada.</p>
 *
 * Execucao: {@code java tests.GClockSimulation}
 */
public class GClockSimulation {

	/** Cria uma politica nova da classe indicada. */
	interface PolicyFactory { AbstractBufferPolicy build(int capacity); }

	/** Executa um trace numa politica e devolve a taxa de acertos (%). */
	static double run(AbstractBufferPolicy policy, int[] trace) {
		for (int ref : trace) {
			String pageId = String.valueOf(ref);
			IPage page = policy.find(pageId);
			if (page == null) {
				IPage newPage = IPage.getInstance();
				newPage.setPageId(pageId);
				newPage.setType(IPage.READ_PAGE); // GCLOCK nao e assimetrico: tipo irrelevante
				policy.insert(newPage);
			}
		}
		long ops = policy.getNumberOfOperation();
		return ops == 0 ? 0 : (policy.getHitCount() * 100.0) / ops;
	}

	/** Carga 1: varredura sequencial em loop (looping reference), classico. */
	static int[] loopingScan(int distinctPages, int loops) {
		List<Integer> t = new ArrayList<>();
		for (int l = 0; l < loops; l++)
			for (int p = 1; p <= distinctPages; p++) t.add(p);
		return toArray(t);
	}

	/** Carga 2: conjunto quente pequeno (80%) + cauda fria (20%) - localidade. */
	static int[] hotCold(int hotPages, int coldPages, int length, long seed) {
		Random r = new Random(seed);
		int[] t = new int[length];
		for (int i = 0; i < length; i++) {
			if (r.nextDouble() < 0.8) t[i] = 1 + r.nextInt(hotPages);            // pagina quente
			else t[i] = hotPages + 1 + r.nextInt(coldPages);                     // pagina fria
		}
		return t;
	}

	/** Carga 3: acesso uniformemente aleatorio. */
	static int[] random(int distinctPages, int length, long seed) {
		Random r = new Random(seed);
		int[] t = new int[length];
		for (int i = 0; i < length; i++) t[i] = 1 + r.nextInt(distinctPages);
		return t;
	}

	/**
	 * Carga 4: conjunto quente intercalado com uma varredura sequencial.
	 * Antes de cada pagina fria (referenciada uma unica vez), tocamos uma pagina
	 * quente (round-robin). As paginas quentes sao acessadas com altissima
	 * frequencia; politicas que as protegem (GCLOCK via contador, LRU via
	 * recencia) devem mante-las, enquanto o FIFO tende a despeja-las.
	 */
	static int[] hotInterleavedScan(int hotPages, int coldPages, int passes) {
		List<Integer> t = new ArrayList<>();
		int hotIdx = 0;
		for (int pass = 0; pass < passes; pass++) {
			for (int c = 0; c < coldPages; c++) {
				t.add(1 + (hotIdx % hotPages));     // pagina quente (id 1..hotPages)
				hotIdx++;
				t.add(hotPages + 1 + c);            // pagina fria distinta (scan)
			}
		}
		return toArray(t);
	}

	/**
	 * Carga de SATURACAO (pior caso do ponteiro): primeiro toca cada pagina do
	 * conjunto residente duas vezes, elevando todos os contadores ao maximo (HC).
	 * Em seguida despeja uma enxurrada de paginas novas e distintas: como todos
	 * os contadores estao no teto, cada insercao obriga o ponteiro a percorrer e
	 * decrementar varias posicoes antes de achar uma vitima -> forca o sweep.
	 */
	static int[] saturationStress(int residentPages, int floodNew) {
		List<Integer> t = new ArrayList<>();
		for (int pass = 0; pass < 2; pass++)                 // satura contadores -> HC
			for (int p = 1; p <= residentPages; p++) t.add(p);
		for (int i = 0; i < floodNew; i++)                   // enxurrada de paginas novas
			t.add(residentPages + 1 + i);
		return toArray(t);
	}

	/**
	 * Carga de VIES DE FREQUENCIA (GCLOCK deve bater o LRU): um nucleo quente e
	 * martelado k vezes (contador saturado), depois uma varredura fria de tamanho
	 * pouco maior que o buffer, e entao o nucleo quente e revisitado. O LRU
	 * despeja o nucleo durante a varredura (perde recencia); o GCLOCK o mantem
	 * porque o contador alto sobrevive aos decrementos do scan.
	 */
	static int[] frequencyBias(int hotPages, int scanPages, int rounds, int hammer) {
		List<Integer> t = new ArrayList<>();
		for (int r = 0; r < rounds; r++) {
			for (int h = 0; h < hammer; h++)                 // martela o nucleo quente
				for (int p = 1; p <= hotPages; p++) t.add(p);
			for (int c = 0; c < scanPages; c++)              // varredura fria (uso unico)
				t.add(hotPages + 1 + r * scanPages + c);
		}
		return toArray(t);
	}

	static int[] toArray(List<Integer> l) {
		int[] a = new int[l.size()];
		for (int i = 0; i < a.length; i++) a[i] = l.get(i);
		return a;
	}

	static void report(String workload, int capacity, int[] trace) {
		PolicyFactory gclock = c -> new GCLOCK(c);
		PolicyFactory lru    = c -> new LRU(c);
		PolicyFactory fifo   = c -> new FIFO(c);

		System.out.printf("%-34s (buffer=%d, refs=%d)%n", workload, capacity, trace.length);
		System.out.printf("    GCLOCK : %6.2f %%%n", run(gclock.build(capacity), trace));
		System.out.printf("    LRU    : %6.2f %%%n", run(lru.build(capacity), trace));
		System.out.printf("    FIFO   : %6.2f %%%n", run(fifo.build(capacity), trace));
		System.out.println();
	}

	/** Roda um GCLOCK ja construido (com tuning aplicado) e devolve o hit ratio. */
	static double runG(GCLOCK g, int[] trace) { return run(g, trace); }

	/**
	 * Relatorio "estilo Buffer Manager": para cada politica imprime ops, miss,
	 * hit e hit ratio na MESMA carga, espelhando o painel da GUI mas de forma
	 * reprodutivel (a string de referencia e identica para as tres).
	 */
	static void reportRaw(String workload, int capacity, int[] trace) {
		System.out.printf("%-44s (buffer=%d, refs=%d)%n", workload, capacity, trace.length);
		System.out.printf("    %-8s %8s %8s %8s %10s%n", "Pol.", "ops", "miss", "hit", "hit %");
		AbstractBufferPolicy[] pols = { new FIFO(capacity), new LRU(capacity), new MRU(capacity), new GCLOCK(capacity) };
		String[] names = { "FIFO", "LRU", "MRU", "GCLOCK" };
		for (int i = 0; i < pols.length; i++) {
			double hr = run(pols[i], trace);
			System.out.printf("    %-8s %8d %8d %8d %9.2f%%%n",
					names[i], pols[i].getNumberOfOperation(),
					pols[i].getMissCount(), pols[i].getHitCount(), hr);
		}
		System.out.println();
	}

	/**
	 * Relatorio de STRESS: para a carga dada, varre varios valores de HC e mostra
	 * hit ratio, numero de substituicoes e custo medio do sweep (decrementos por
	 * substituicao). Evidencia o trade-off: HC alto retem melhor mas o ponteiro
	 * gira mais.
	 */
	static void stressReport(String workload, int capacity, int[] trace, int[] hcValues) {
		System.out.printf("%-40s (buffer=%d, refs=%d)%n", workload, capacity, trace.length);
		System.out.printf("    %-12s %8s %9s %13s %11s%n",
				"HC", "hit %", "subst.", "sweep/subst.", "sweep max");
		for (int hc : hcValues) {
			GCLOCK g = new GCLOCK(capacity);
			g.setTuning(1, hc);
			double hr = runG(g, trace);
			System.out.printf("    HC=%-9d %7.2f %9d %13.2f %11d%n",
					hc, hr, g.getReplacementCount(), g.getAvgSweepSteps(),
					g.getMaxSweepInOneReplacement());
		}
		System.out.println();
	}

	public static void main(String[] args) {

		// --- Teste de sanidade pequeno e deterministico --------------------
		// buffer=3, trace = 1 2 3 1 4 1 2 5
		// Esperado: as duas primeiras refs a 1 (apos o miss inicial) geram hits.
		System.out.println("== Teste de sanidade (buffer=3) ==");
		int[] tiny = { 1, 2, 3, 1, 4, 1, 2, 5 };
		AbstractBufferPolicy g = new GCLOCK(3);
		double hr = run(g, tiny);
		System.out.printf("    GCLOCK hits=%d miss=%d ops=%d -> %.2f%%%n",
				g.getHitCount(), g.getMissCount(), g.getNumberOfOperation(), hr);
		System.out.println("    Estado final do relogio: " + g.getPages());
		System.out.println();

		// --- Comparacao por carga de trabalho ------------------------------
		System.out.println("== Comparacao de taxa de acerto (hit ratio) ==\n");

		report("Carga 1: Looping Scan",        4,  loopingScan(6, 50));
		report("Carga 2: Hot/Cold (localidade)", 20, hotCold(15, 200, 20000, 42));
		report("Carga 3: Aleatoria uniforme",   50, random(200, 20000, 7));
		report("Carga 4: Hot intercalado + Scan", 20, hotInterleavedScan(8, 100, 5));

		System.out.println("Observacao: GCLOCK aproxima o LRU dando 'segunda chance'");
		System.out.println("via contadores; em cargas com conjunto quente reusado ele");
		System.out.println("preserva paginas frequentes melhor que o FIFO.");
		System.out.println();

		// --- FORCANDO O GCLOCK: cargas adversarias --------------------------
		System.out.println("== FORCANDO O GCLOCK ==\n");

		// (A) Vies de frequencia: GCLOCK deve superar o LRU.
		int[] freq = frequencyBias(4, 22, 30, 6);
		System.out.println("Carga A: Vies de frequencia (GCLOCK x LRU x FIFO)");
		System.out.printf("    buffer=20, refs=%d%n", freq.length);
		System.out.printf("    GCLOCK : %6.2f %%%n", run(new GCLOCK(20), freq));
		System.out.printf("    LRU    : %6.2f %%%n", run(new LRU(20), freq));
		System.out.printf("    FIFO   : %6.2f %%%n", run(new FIFO(20), freq));
		System.out.println();

		// (B) Saturacao: pior caso do ponteiro (todos os contadores no teto).
		stressReport("Carga B: Saturacao (custo do sweep)",
				16, saturationStress(16, 5000), new int[] { 1, 2, 4, 8 });

		// (C) Mesma carga de vies de frequencia variando HC (retencao x custo).
		stressReport("Carga C: Vies de frequencia variando HC",
				20, freq, new int[] { 1, 2, 4, 8 });

		// (D) Cenario da GUI, reproduzido: 1 pagina QUENTE reusada + frias
		// rotativas, buffer pequeno. E o teste hot/cold que a GUI nao consegue
		// medir bem (parser de 1 comando + tabelas minusculas). Aqui a carga e
		// identica para as tres politicas -> comparacao justa.
		System.out.println();
		reportRaw("Carga D: Cenario GUI (1 quente + frias rotativas)",
				2, hotInterleavedScan(1, 4, 50));

		// (E) Looping scan: varredura ciclica de N paginas > buffer. Aqui o MRU
		// brilha (despeja a pagina recem-usada, que so volta no fim do ciclo),
		// enquanto LRU/GCLOCK/FIFO sofrem com a anomalia de Belady.
		reportRaw("Carga E: Looping Scan (MRU brilha)",
				4, loopingScan(6, 60));

		System.out.println("Leitura: na Carga B o 'sweep max' explode com HC (giro do ponteiro");
		System.out.println("no pior caso ~ buffer*(HC-1)); a media e baixa porque apos o pico");
		System.out.println("inicial os contadores ficam baixos e o GCLOCK se estabiliza.");
		System.out.println("Na Carga C, HC maior eleva o hit ratio ao proteger o nucleo quente");
		System.out.println("- o trade-off classico de tuning do GCLOCK (NICOLA et al., 1992).");
	}
}
