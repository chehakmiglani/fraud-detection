-- Records a batch of payments and returns each account's earlier activity.
-- KEYS   sender history, receiver history, for each payment in turn
-- ARGV   1h ms, 24h ms, keep ms, then paymentId, time (ms), cents for each payment
-- Safe to repeat: the member is the payment itself, so a retry overwrites its own entry.
-- Payments are handled in order, so later ones in a batch see earlier ones.
local hour, day, keep = tonumber(ARGV[1]), tonumber(ARGV[2]), tonumber(ARGV[3])
local out = {}
for k = 1, #KEYS do
  local a = 4 + math.floor((k - 1) / 2) * 3
  local t = tonumber(ARGV[a + 1])
  local member = ARGV[a + 2] .. ':' .. ARGV[a]
  local c1, s1, c24, s24 = 0, 0, 0, 0
  local rows = redis.call('ZRANGEBYSCORE', KEYS[k], string.format('%.0f', t - day), '(' .. ARGV[a + 1], 'WITHSCORES')
  for i = 1, #rows, 2 do
    if rows[i] ~= member then
      local cents = tonumber(string.match(rows[i], '^(%d+):'))
      c24 = c24 + 1
      s24 = s24 + cents
      if tonumber(rows[i + 1]) >= t - hour then
        c1 = c1 + 1
        s1 = s1 + cents
      end
    end
  end
  redis.call('ZADD', KEYS[k], ARGV[a + 1], member)
  redis.call('ZREMRANGEBYSCORE', KEYS[k], '-inf', string.format('(%.0f', t - keep))
  redis.call('PEXPIRE', KEYS[k], ARGV[3])
  out[k] = string.format('%d %.0f %d %.0f', c1, s1, c24, s24)
end
return out
