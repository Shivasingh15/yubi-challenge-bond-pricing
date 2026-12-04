const form = document.getElementById('pricing-form');
const submitBtn = document.getElementById('price-submit-btn');
const samplesBtn = document.getElementById('load-samples-btn');
const statusBanner = document.getElementById('form-status');

function setStatus(message, isError = false) {
  statusBanner.textContent = message;
  statusBanner.classList.toggle('error', isError);
}

function buildPayload() {
  const data = new FormData(form);
  const couponPct = Number(data.get('couponRate'));
  const yieldPct = Number(data.get('flatYield'));
  return {
    termSheet: {
      instrumentId: String(data.get('instrumentId')).trim(),
      faceValue: Number(data.get('faceValue')),
      issueDate: data.get('issueDate'),
      maturityDate: data.get('maturityDate'),
      couponRate: couponPct / 100.0,
      frequency: data.get('frequency'),
      dayCount: data.get('dayCount'),
      businessDayConvention: 'MODIFIED_FOLLOWING',
      calendarCode: 'IN_DEBT'
    },
    marketData: {
      settlementDate: data.get('settlementDate'),
      flatYield: yieldPct / 100.0
    },
    elasticityCoeff: Number(data.get('elasticityCoeff'))
  };
}

function renderPricing(result, elasticity) {
  document.getElementById('kpi-dirty').textContent = Number(result.dirtyPrice).toFixed(4);
  document.getElementById('kpi-clean').textContent = Number(result.cleanPrice).toFixed(4);
  document.getElementById('kpi-accrued').textContent = Number(result.accruedInterest).toFixed(4);
  document.getElementById('kpi-ytm').textContent = `${(Number(result.yieldToMaturity) * 100).toFixed(4)}%`;
  document.getElementById('kpi-moddur').textContent = Number(result.modifiedDuration).toFixed(4);
  document.getElementById('kpi-conv').textContent = Number(result.convexity).toFixed(4);
  document.getElementById('kpi-dv01').textContent = Number(result.dv01).toFixed(4);
  document.getElementById('kpi-clearing').textContent =
    `${(Number(elasticity.clearingYield) * 100).toFixed(3)}% (${Number(elasticity.marginalFundingCostBps).toFixed(1)} bps)`;

  const eBody = document.getElementById('elasticity-tbody');
  eBody.replaceChildren();
  for (const pt of elasticity.sensitivityGrid) {
    const tr = document.createElement('tr');
    const cells = [
      `${pt.yieldShockBps >= 0 ? '+' : ''}${pt.yieldShockBps} bps`,
      `${(Number(pt.yieldToMaturity) * 100).toFixed(3)}%`,
      Number(pt.cleanPrice).toFixed(4),
      Number(pt.quantityDemanded).toFixed(2),
      Number(pt.grossProceeds).toLocaleString(),
      Number(pt.pointElasticity).toFixed(2)
    ];
    cells.forEach((txt, idx) => {
      const cell = document.createElement(idx === 0 ? 'th' : 'td');
      cell.textContent = txt;
      tr.appendChild(cell);
    });
    eBody.appendChild(tr);
  }

  const sBody = document.getElementById('schedule-tbody');
  sBody.replaceChildren();
  for (const cf of result.schedule) {
    const tr = document.createElement('tr');
    const cells = [
      String(cf.periodIndex),
      cf.accrualStart,
      cf.accrualEnd,
      cf.paymentDate,
      Number(cf.yearFraction).toFixed(6),
      `${(Number(cf.couponRate) * 100).toFixed(2)}%`,
      Number(cf.couponAmount).toFixed(4),
      Number(cf.principalAmount).toFixed(4),
      Number(cf.totalAmount).toFixed(4)
    ];
    cells.forEach((txt, idx) => {
      const cell = document.createElement(idx === 0 ? 'th' : 'td');
      cell.textContent = txt;
      tr.appendChild(cell);
    });
    sBody.appendChild(tr);
  }
}

async function runValuation() {
  if (!form.reportValidity()) {
    setStatus('Please fix highlighted fields before valuing.', true);
    return;
  }
  submitBtn.disabled = true;
  setStatus('Pricing bond and solving market-clearing elasticity...');
  try {
    const { termSheet, marketData, elasticityCoeff } = buildPayload();
    const priceResp = await fetch('/api/v1/bonds/price', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ termSheet, marketData })
    });
    const priceData = await priceResp.json();
    if (!priceResp.ok) {
      throw new Error(priceData.message || 'Valuation failed');
    }

    const elasResp = await fetch('/api/v1/bonds/elasticity', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        termSheet,
        marketData,
        modelType: 'CONSTANT_ELASTICITY',
        basePrice: priceData.cleanPrice,
        baseQuantity: 1000,
        elasticityCoefficient: elasticityCoeff,
        targetIssuanceQuantity: 1100
      })
    });
    const elasData = await elasResp.json();
    if (!elasResp.ok) {
      throw new Error(elasData.message || 'Elasticity analysis failed');
    }

    renderPricing(priceData, elasData);
    setStatus(`Valued ${priceData.instrumentId} (${priceData.solverMethod}).`);
  } catch (err) {
    setStatus(err.message, true);
  } finally {
    submitBtn.disabled = false;
  }
}

form.addEventListener('submit', (e) => {
  e.preventDefault();
  runValuation();
});

let samplePresets = [];
let sampleCursor = 0;

samplesBtn.addEventListener('click', async () => {
  setStatus('Loading institutional archetype into workbench...');
  try {
    if (samplePresets.length === 0) {
      const resp = await fetch('/api/v1/samples');
      const data = await resp.json();
      samplePresets = data.presets || [];
    }
    if (samplePresets.length > 0) {
      const preset = samplePresets[sampleCursor % samplePresets.length];
      sampleCursor++;
      document.getElementById('instrumentId').value = preset.instrumentId;
      document.getElementById('faceValue').value = preset.faceValue;
      document.getElementById('issueDate').value = preset.issueDate;
      document.getElementById('maturityDate').value = preset.maturityDate;
      document.getElementById('settlementDate').value = preset.settlementDate;
      document.getElementById('couponRate').value = Number(preset.couponRatePct).toFixed(2);
      document.getElementById('frequency').value = preset.frequency;
      document.getElementById('dayCount').value = preset.dayCount;
      document.getElementById('flatYield').value = Number(preset.yieldPct).toFixed(4);
      setStatus(`Loaded archetype ${sampleCursor}/${samplePresets.length}: ${preset.instrumentId}`);
    }
    await runValuation();
  } catch (err) {
    setStatus(err.message, true);
  }
});

window.addEventListener('DOMContentLoaded', runValuation);
