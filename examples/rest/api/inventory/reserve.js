// The inventory's reserve operation as a Vercel function. With the project's root directory set to examples/rest,
// it answers POST https://<project>.vercel.app/api/inventory/reserve. See inventory.js for how it behaves.

const { reserve, delayMs } = require('../../inventory');

module.exports = async (request, response) => {
  if (request.method !== 'POST') {
    response.status(405).send('POST a call to this address');
    return;
  }
  try {
    // Vercel parses a JSON body; parse it here if it arrives as text.
    const call = typeof request.body === 'string' ? JSON.parse(request.body) : request.body;
    const answer = reserve(call, 'vercel');
    await new Promise(done => setTimeout(done, delayMs(answer)));
    response.status(200).json(answer);
  } catch (error) {
    response.status(400).send(String(error));
  }
};
