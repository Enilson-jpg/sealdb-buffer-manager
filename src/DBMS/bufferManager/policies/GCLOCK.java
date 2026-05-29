package DBMS.bufferManager.policies;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.logging.Level;

import DBMS.Kernel;
import DBMS.bufferManager.IPage;

/**
 * GCLOCK (Generalized Clock) buffer replacement policy.
 *
 * <p>O algoritmo Clock (tambem conhecido como Second Chance) usa uma lista
 * circular de paginas com um ponteiro. O GCLOCK e uma generalizacao do Clock:
 * em vez de um bit de referencia (0 ou 1), cada pagina possui um <b>contador de
 * referencia</b>, de forma semelhante a politica LFU.</p>
 *
 * <p>Comportamento (conforme a fundamentacao teorica do trabalho):</p>
 * <ul>
 *   <li>Cada pagina nova entra na lista circular com o contador igual a
 *       {@code IC} (Initial Counter).</li>
 *   <li>Quando ocorre um <i>hit</i>, o contador da pagina e definido para
 *       {@code HC} (Hit Counter).</li>
 *   <li>Quando o buffer esta cheio e e preciso escolher uma vitima, o ponteiro
 *       e consultado: se o contador da pagina apontada for igual a 0, essa
 *       pagina e a vitima; a pagina nova ocupa exatamente essa posicao e o
 *       ponteiro avanca. Caso contrario, o contador e decrementado em 1, o
 *       ponteiro avanca e o processo se repete ate encontrar um contador 0.</li>
 * </ul>
 *
 * <p>Dois parametros de ajuste sao usados: {@code IC} e {@code HC}
 * (NICOLA et al., 1992).</p>
 *
 * <p>O contador de referencia e mantido em um mapa paralelo
 * ({@link #referenceCounter}) porque a interface {@link IPage} nao expoe um
 * campo de contador generico. O {@code getHitCount()} da pagina e um contador
 * monotonico usado apenas para visualizacao na GUI e nao serve para o
 * envelhecimento do GCLOCK.</p>
 */
public class GCLOCK extends AbstractBufferPolicy {

	/** Lista circular de paginas residentes no buffer. */
	protected List<IPage> clock = Collections.synchronizedList(new ArrayList<IPage>());

	/** Contador de referencia (GCLOCK) de cada pagina residente. */
	protected HashMap<IPage, Integer> referenceCounter = new HashMap<IPage, Integer>();

	/** Ponteiro do relogio (indice na lista circular). */
	protected int pointer = 0;

	/** IC - Initial Counter: valor do contador para paginas recem inseridas. */
	protected int IC = 1;

	/** HC - Hit Counter: valor do contador atribuido quando ocorre um hit. */
	protected int HC = 2;

	/** Instrumentacao: numero de substituicoes (vitimas despejadas). */
	protected long replacementCount = 0;

	/** Instrumentacao: passos de "segunda chance" (decrementos) no sweep. */
	protected long sweepSteps = 0;

	/** Instrumentacao: maior giro do ponteiro numa unica substituicao. */
	protected long maxSweepInOneReplacement = 0;

	public GCLOCK(Integer capacity) {
		super(capacity);
	}

	/** Ajusta os parametros de tuning IC e HC (para experimentos). */
	public void setTuning(int ic, int hc) {
		this.IC = ic;
		this.HC = hc;
	}

	/** Numero total de substituicoes realizadas. */
	public long getReplacementCount() { return replacementCount; }

	/** Numero total de decrementos (giros extras do ponteiro) no sweep. */
	public long getSweepSteps() { return sweepSteps; }

	/** Custo medio do sweep: decrementos por substituicao. */
	public double getAvgSweepSteps() {
		return replacementCount == 0 ? 0.0 : (double) sweepSteps / replacementCount;
	}

	/** Pior caso observado: maior numero de giros numa unica substituicao. */
	public long getMaxSweepInOneReplacement() { return maxSweepInOneReplacement; }

	/**
	 * Procura uma pagina pelo seu identificador.
	 * Em caso de hit, o contador de referencia e elevado para HC.
	 * Em caso de miss, retorna null (o BufferManager chamara insert()).
	 */
	public synchronized IPage find(String pageId) {

		super.numberOfOperation++;

		for (int i = 0; i < clock.size(); i++) {
			IPage page = clock.get(i);
			if (page != null && page.getPageId().equals(pageId)) {
				hit(page);
				return page;
			}
		}

		super.missCount++;

		return null;
	}

	/**
	 * Trata um hit: contabiliza, eleva o contador de referencia para HC e
	 * notifica o listener da GUI.
	 */
	protected void hit(IPage p) {
		action(() -> {
			super.hitCount++;
			p.addHitCount();
			referenceCounter.put(p, HC);
			if (policyListener != null) policyListener.hit(p);
		});
	}

	/**
	 * Insere uma pagina nova (sempre apos um miss).
	 * Enquanto ha espaco livre, apenas anexa a pagina a lista circular.
	 * Quando o buffer esta cheio, executa a substituicao (clock sweep).
	 */
	public void insert(IPage p) {
		action(() -> {

			if (clock.size() < super.capacity) {
				// Buffer ainda nao esta cheio: aloca frame e anexa a lista.
				alloc(p);
				referenceCounter.put(p, IC);
				clock.add(p);
				if (policyListener != null) policyListener.insert(p);
			} else {
				// Buffer cheio: encontra a vitima girando o relogio.
				replacement(p);
			}
		});
	}

	/**
	 * Clock sweep: percorre a lista circular a partir do ponteiro.
	 * Se o contador da pagina apontada for 0, ela e a vitima e a pagina nova
	 * toma sua posicao. Caso contrario, decrementa o contador e avanca.
	 */
	public void replacement(IPage newPage) {
		action(() -> {

			long stepsThisReplacement = 0;

			while (true) {

				if (pointer >= clock.size()) pointer = 0;

				IPage candidate = clock.get(pointer);
				int count = referenceCounter.getOrDefault(candidate, 0);

				if (count <= 0) {
					// Vitima encontrada na posicao atual do ponteiro.
					if (stepsThisReplacement > maxSweepInOneReplacement)
						maxSweepInOneReplacement = stepsThisReplacement;
					replaceInPlace(candidate, newPage);
					return;
				} else {
					// Segunda chance: decrementa e avanca o ponteiro.
					sweepSteps++;
					stepsThisReplacement++;
					referenceCounter.put(candidate, count - 1);
					pointer = (pointer + 1) % clock.size();
				}
			}
		});
	}

	/**
	 * Substitui a vitima pela pagina nova na MESMA posicao circular,
	 * preservando a semantica do relogio, e avanca o ponteiro.
	 */
	private void replaceInPlace(IPage victim, IPage newPage) {
		action(() -> {

			int position = pointer;
			replacementCount++;

			// Remove a vitima: libera o frame (faz flush se dirty) e notifica.
			referenceCounter.remove(victim);
			free(victim);
			if (policyListener != null) policyListener.remove(victim);
			if (policyListener != null) policyListener.setLastRemoved(victim);

			// Coloca a pagina nova na mesma posicao circular com contador IC.
			alloc(newPage);
			referenceCounter.put(newPage, IC);
			clock.set(position, newPage);
			if (policyListener != null) policyListener.insert(newPage);

			// O ponteiro avanca para a proxima posicao.
			pointer = (pointer + 1) % clock.size();
		});
	}

	/**
	 * Remocao externa de uma pagina (ex.: durante o shutdown/flush).
	 */
	public void remove(IPage p) {
		action(() -> {

			int index = clock.indexOf(p);
			if (index < 0) {
				Kernel.log(this.getClass(), "Page " + p.getPageId() + " to be removed not found", Level.SEVERE);
			} else {
				clock.remove(index);
				referenceCounter.remove(p);
				// Mantem o ponteiro coerente apos a remocao.
				if (clock.isEmpty()) {
					pointer = 0;
				} else if (index < pointer || pointer >= clock.size()) {
					pointer = (pointer - 1 + clock.size()) % clock.size();
				}
			}

			free(p);
			if (policyListener != null) policyListener.remove(p);
			if (policyListener != null) policyListener.setLastRemoved(p);
		});
	}

	public String toString() {
		return getName();
	}

	@Override
	public String getName() {
		return "Generalized Clock (GCLOCK)";
	}

	@Override
	public List<IPage> getPages() {
		List<IPage> newList = Collections.synchronizedList(new ArrayList<IPage>());
		action(() -> {
			newList.addAll(clock);
		});
		return newList;
	}

	@Override
	public void setPolicyListener(BufferPolicyListener listener) {
		policyListener = listener;
	}

	@Override
	protected void logicRemoveAll() {
		action(() -> {
			clock.clear();
			referenceCounter.clear();
			pointer = 0;
		});
	}

	public void savePage() {
		SimpleDateFormat dt = new SimpleDateFormat("yyyy-MM-dd hh-mm");
		String date = dt.format(new Date());

		try {
			PrintWriter logRequests = new PrintWriter(new FileWriter(new File(date + " " + getName() + ".pages"), true));
			for (IPage p : clock) {
				logRequests.println(p.getPageId() + " [" + p.getType() + "] counter=" + referenceCounter.getOrDefault(p, 0));
			}
			logRequests.close();
		} catch (IOException e) {
			e.printStackTrace();
		}
	}

	@Override
	public int getCurrentNumberOfPages() {
		return clock.size();
	}

}
