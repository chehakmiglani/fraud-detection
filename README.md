# Real-time fraud detection

[![Tests](https://github.com/chehakmiglani/fraud-detection/actions/workflows/ci.yml/badge.svg)](https://github.com/chehakmiglani/fraud-detection/actions/workflows/ci.yml)

**[See the results page](https://chehakmiglani.github.io/fraud-detection/)** with recordings of the crash tests.

Every payment is approved, sent to a person, or blocked within milliseconds, and the reason is stored for good.

```
payment -> Kafka -> decision service (2 copies) -> PostgreSQL: decision, reasons, outgoing event
                      |  history from Redis            |
                      |  rules + XGBoost score         v
                      |                              Kafka: decisions topic
                      +-> metrics -> Prometheus -> Grafana
```

![Dashboard during a replay of generated payments](docs/dashboard.jpg)

## Results so far

**These use generated data, not PaySim.** They prove the pipeline works. The fraud patterns were written by us,
so the precision and recall below say nothing about real fraud. See "Use the real PaySim file".

Replay of the test period: 234,588 payments at 4,000 per second, 2% sent twice. 201,903 of them count for the scores.

| | Precision | Recall |
|---|---|---|
| Blocked | 0.93 | 0.87 |
| Blocked or sent to review | 0.35 | 0.95 |

| Test | Payments | Lost | Decided twice | Longest pause | p99 |
|---|---|---|---|---|---|
| Normal, 4,000/s | 234,588 | 0 | 0 | 0.05 s | 53 ms |
| Both decision services killed | 60,000 | 0 | 0 | 18.9 s | 20 s |
| Kafka, PostgreSQL, Redis killed in turn | 75,000 | 0 | 0 | 24.4 s | 5 s |
| Kubernetes: one pod force-deleted, then rolling restart, 1,000/s | 60,000 | 0 | 0 | 0.5 s | 1.8 s |

Latency runs from Kafka accepting a payment to Kafka accepting its decision, leaving out the first quarter of each
run. It was measured on one laptop that was also running other containers. Full numbers are in `reports/`.

## Start the live demo

[![Open in GitHub Codespaces](https://github.com/codespaces/badge.svg)](https://codespaces.new/chehakmiglani/fraud-detection?quickstart=1)

This starts the whole system on a temporary GitHub computer and opens the live dashboard, fed by two made-up payments a
second. Choose the 2-core machine. The first start takes several minutes. It uses the free Codespaces hours of whoever
clicks it, so [delete the codespace](https://github.com/codespaces) afterwards. If the dashboard does not open by itself,
open the **Ports** tab and click the globe next to *Live dashboard*. To let other people see it, right-click that port and
set its visibility to public.

On your own computer with Docker, `bash deploy/demo.sh` does the same.

## Run it

Needs Docker, Java 17 or newer, Maven and Python 3.13. On Windows, keep the project in a short path such as `C:\dev\fraud`:
Python fails on paths over 260 characters.

```powershell
python -m venv .venv
.venv\Scripts\Activate.ps1
pip install -r requirements.txt
python tools/setup_env.py                       # random local passwords
cd ml; python -m fraudml.generate; python -m fraudml.train; cd ..
docker compose up -d --build --wait
python tools/replay.py --label full
```

- Dashboard: http://localhost:13000
- Why was a payment stopped? http://localhost:18080/decisions/PAYMENT_ID

Crash tests, which exit with an error if a payment is lost or doubled:

```powershell
python tools/replay.py --limit 60000 --rate 2000 --crash decision-service --label crash-service
python tools/replay.py --limit 75000 --rate 1500 --crash kafka postgres redis --label crash-infrastructure
```

Tests: `pytest` for Python, and `mvn verify` in `decision-service` (starts real Kafka, Redis and PostgreSQL in Docker).

### Use the real PaySim file

Download the PaySim CSV from Kaggle, save it as `data/paysim.csv`, then run `python -m fraudml.train` again and rebuild
with `docker compose up -d --build --wait`. It is picked up instead of the generated data; nothing else changes.

### Kubernetes

Put `DB_PASSWORD=...` in `k8s/secret.env`, make the `fraud-decision-service:1.0.0` image available to the cluster, then
`kubectl apply -k k8s`. Kafka, Redis and PostgreSQL run as single copies there, which is fine for testing only.

## Put it online all the time

**This Azure setup is prepared and validated, but has not been deployed yet.**

One Azure server runs everything and shows the live dashboard over HTTPS, fed by two made-up payments a second. Visitors
can look but not sign in or change anything. Only ports 80 and 443 are open; SSH is closed.

**Cost:** the default server (B2ms, Central India) was listed at about 65 USD a month in December 2026, plus disk and IP address.
The budget emails you; it does **not** stop the spending. Turn the server off when you do not need it.

You need [Azure CLI](https://learn.microsoft.com/cli/azure/install-azure-cli-windows),
[Terraform](https://developer.hashicorp.com/terraform/install), this repository public on GitHub, and an SSH key
(`ssh-keygen -t ed25519`).

```powershell
az login
cd deploy/azure
copy example.tfvars terraform.tfvars      # then fill it in
terraform init
terraform plan -out plan.tfplan
terraform apply plan.tfplan
```

The site answers roughly 10 minutes after `apply` finishes, while the server installs and builds. `terraform output` shows the
address, the command that updates the server to the newest code, and the command that switches it off. `terraform destroy`
removes everything, including the data.

If the page never appears, read the install log:

```powershell
az vm run-command invoke -g rg-YOUR-NAME -n server --command-id RunShellScript --scripts "tail -50 /var/log/cloud-init-output.log"
```

Each decision takes about 1 KB and is kept forever, so two payments a second use roughly 5 GB a month of the 64 GB disk.

## How it decides

| Result | When |
|---|---|
| Block | Score at or above the block limit, or two rules match |
| Review | Score at or above the review limit, one rule matches, or history is unavailable |
| Approve | Everything else |

Rules: the payment takes 99-100% of the sender's balance; the sender made 4 or more payments in the past hour.
The limits are chosen on the validation period (95% block precision, 0.2% of payments to people) and never on the test period.

## Choices worth explaining

- **No after-payment balances.** `newbalanceOrig` and `newbalanceDest` do not exist when the decision is made, and PaySim
  cancels fraudulent payments, so those columns give the answer away. Many published PaySim results use them.
- **Split by time.** Train on the first 70%, choose limits on the next 10%, test on the last 20%.
- **One rule alone cannot block.** On validation data, letting it do so cut block precision from 0.95 to 0.86.
- **Retries count once.** The payment ID is the primary key, and also the entry in Redis, so repeats change nothing. The same ID
  with different contents is stored in `payment_conflicts`.
- **Nothing is lost.** Kafka moves on only after PostgreSQL commits. The outgoing event is saved in that same commit and sent
  afterwards (an "outbox").
- **Events can repeat.** After a crash the same decision may be published twice (24 of 60,000 in the crash test), always with
  the same contents. Whoever reads `decisions` must ignore payment IDs they have already handled.
- **Python and Java must agree.** `model/golden.jsonl` holds payments scored in Python; a Java test must reproduce every feature
  exactly and every score to within 0.00001.
- **The model runs inside the Java service**, so there is no extra network call.

## Known limits

- Payments are ordered per sender, not per receiver. Receiver history can miss a payment that is being handled at the same
  moment: 99.8% of live payments had exactly the training features in normal running, and 88% in the run with both services killed.
- Payments decided while Redis is down go to review and never enter Redis history. In the test that was 8,099 payments.
- A payment that the sending system never hands to Kafka cannot be protected here. The sender must retry until Kafka confirms.
- Right after a restart, a slow first answer from Redis can send some payments to review: up to 2,099 of 40,000 in one crash run.
- The decision lookup has no login, and local Kafka and Redis have no passwords. Compose ports are open to this machine only.
